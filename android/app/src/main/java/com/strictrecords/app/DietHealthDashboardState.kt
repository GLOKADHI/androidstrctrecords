@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToInt

/**
 * Pure domain state, dark-green visual tokens, calculators, and unified evidence aggregators
 * for the StrictRecords Diet & Health Wellness Dashboard.
 *
 * Strictly uses real backend/local data — never fabricates metrics, scores, or images.
 */
object DietHealthDashboardState {

    // ── Exact StrictRecords Tropical Wellness Palette (Dark Monsoon + Light Summer Day) ──
    val BG: String get() = EverydayTropicalTheme.palette().bg
    val CARD_PRIMARY: String get() = EverydayTropicalTheme.palette().surface
    val CARD_SECONDARY: String get() = EverydayTropicalTheme.palette().surfaceLow
    val CARD_ELEVATED: String get() = EverydayTropicalTheme.palette().elevated
    val ACCENT_GREEN: String get() = EverydayTropicalTheme.palette().green
    val ACCENT_GREEN_SOFT: String get() = EverydayTropicalTheme.palette().greenSoft
    val WATER_BLUE: String get() = EverydayTropicalTheme.palette().teal
    val WATER_BLUE_SOFT: String get() = EverydayTropicalTheme.palette().tealSoft
    val WARNING: String get() = EverydayTropicalTheme.palette().amber
    val WARNING_SOFT: String get() = EverydayTropicalTheme.palette().amberSoft
    val ERROR: String get() = EverydayTropicalTheme.palette().error
    val ERROR_SOFT: String get() = EverydayTropicalTheme.palette().errorSoft
    val TEXT_PRIMARY: String get() = EverydayTropicalTheme.palette().textPrimary
    val TEXT_SECONDARY: String get() = EverydayTropicalTheme.palette().textSecondary
    val BORDER: String get() = EverydayTropicalTheme.palette().border
    val BORDER_SUBTLE: String get() = EverydayTropicalTheme.palette().border
    val ON_ACCENT_GREEN: String get() = if (EverydayTropicalTheme.isLight()) EverydayTropicalTheme.palette().onForest else "#030907"

    const val PRESERVE_COLOR_TAG = "tropical_preserve_color"

    fun cardDrawable(
        density: Float,
        fillHex: String = CARD_PRIMARY,
        strokeHex: String = BORDER,
        radiusDp: Int = 16,
        strokeDp: Int = 1
    ): GradientDrawable = GradientDrawable().apply {
        setColor(Color.parseColor(fillHex))
        cornerRadius = radiusDp * density
        if (strokeDp > 0) {
            setStroke((strokeDp * density).toInt().coerceAtLeast(1), Color.parseColor(strokeHex))
        }
    }

    fun gradientCardDrawable(
        density: Float,
        startHex: String,
        endHex: String,
        strokeHex: String = BORDER,
        radiusDp: Int = 16,
        strokeDp: Int = 1
    ): GradientDrawable = GradientDrawable(
        GradientDrawable.Orientation.TL_BR,
        intArrayOf(Color.parseColor(startHex), Color.parseColor(endHex))
    ).apply {
        cornerRadius = radiusDp * density
        if (strokeDp > 0) {
            setStroke((strokeDp * density).toInt().coerceAtLeast(1), Color.parseColor(strokeHex))
        }
    }

    fun formatIsoUtcNow(): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        sdf.timeZone = TimeZone.getTimeZone("UTC")
        return sdf.format(Date())
    }

    fun formatDisplayDate(dateIso: String): String {
        return try {
            val parser = SimpleDateFormat("yyyy-MM-dd", Locale.US)
            val parsed = parser.parse(dateIso)
            if (parsed != null) {
                SimpleDateFormat("EEEE, MMM d, yyyy", Locale.US).format(parsed)
            } else {
                dateIso
            }
        } catch (_: Exception) {
            dateIso
        }
    }

    // ── C. Dashboard Overview ──

    data class DashboardOverviewState(
        val dateIso: String,
        val formattedDate: String,
        val overallProgressPct: Int,
        val activityPct: Int,
        val activityActual: Int,
        val activityTarget: Int,
        val activityMetric: String,
        val activityGateStatus: String,
        val isActivityEligible: Boolean,
        val waterCompleted: Int,
        val waterTarget: Int,
        val waterPct: Int,
        val waterPointsToday: Int,
        val mealsLoggedCount: Int,
        val mealsTotalMandatory: Int
    )

    fun computeDashboardOverview(
        dateIso: String,
        goalData: JSONObject?,
        hydrationSummary: DailyHydrationSummary?,
        nutritionSummary: NutritionSummaryState,
        overviewData: JSONObject?
    ): DashboardOverviewState {
        val goalObj = goalData?.optJSONObject("goal")
        val rawActivityPct = goalObj?.optDouble("completion_pct", 0.0) ?: 0.0
        val activityPct = rawActivityPct.roundToInt().coerceIn(0, 100)
        val activityActual = (goalObj?.optDouble("actual_value", 0.0) ?: 0.0).roundToInt()
        val activityTarget = (goalObj?.optDouble("target_value", 450.0) ?: 450.0).roundToInt().coerceAtLeast(1)
        val activityMetric = goalObj?.optString("target_metric", "ACTIVE_CALORIES")
            ?.ifBlank { "ACTIVE_CALORIES" } ?: "ACTIVE_CALORIES"

        val ytEligObj = overviewData?.optJSONObject("report")?.optJSONObject("youtube_reward_eligibility")
        val isEnforced = overviewData?.optJSONObject("settings")
            ?.optBoolean("enforce_youtube_health_qualification", true) ?: true
        val isEligible = rawActivityPct >= 70.0 || (ytEligObj?.optBoolean("eligible", false) == true)
        val gateStatus = when {
            !isEnforced -> "NOT APPLIED"
            isEligible -> "ELIGIBLE"
            else -> "OPTED-IN"
        }

        val slots = hydrationSummary?.slots.orEmpty()
        val nonExemptSlots = slots.count { it.status != HydrationSlotStatus.EXEMPT }
        val waterTarget = if (nonExemptSlots > 0) nonExemptSlots else slots.size
        val waterCompleted = hydrationSummary?.acceptedChecks ?: 0
        val waterPct = if (waterTarget > 0) {
            ((waterCompleted.toDouble() / waterTarget.toDouble()) * 100.0).roundToInt().coerceIn(0, 100)
        } else {
            0
        }
        val waterPointsToday = hydrationSummary?.pointsEarnedToday ?: 0

        val mealsLogged = listOf(
            nutritionSummary.breakfast,
            nutritionSummary.lunch,
            nutritionSummary.dinner
        ).count { it.dishCount > 0 || it.isSkipped }
        val mealPct = ((mealsLogged.toDouble() / 3.0) * 100.0).roundToInt().coerceIn(0, 100)

        // Overall daily progress derived purely from real completed components (no fabricated baseline)
        val overallPct = ((activityPct + waterPct + mealPct) / 3.0).roundToInt().coerceIn(0, 100)

        return DashboardOverviewState(
            dateIso = dateIso,
            formattedDate = formatDisplayDate(dateIso),
            overallProgressPct = overallPct,
            activityPct = activityPct,
            activityActual = activityActual,
            activityTarget = activityTarget,
            activityMetric = activityMetric,
            activityGateStatus = gateStatus,
            isActivityEligible = isEligible,
            waterCompleted = waterCompleted,
            waterTarget = waterTarget,
            waterPct = waterPct,
            waterPointsToday = waterPointsToday,
            mealsLoggedCount = mealsLogged,
            mealsTotalMandatory = 3
        )
    }

    // ── D & E. Hydration Slot Mapping & Timeline ──

    enum class HydrationDisplayStatus(val label: String, val colorHex: String, val softBgHex: String) {
        UPCOMING("Upcoming", TEXT_SECONDARY, CARD_SECONDARY),
        OPEN("Open", WATER_BLUE, WATER_BLUE_SOFT),
        SUBMITTED("Submitted", WARNING, WARNING_SOFT),
        APPROVED("Approved", ACCENT_GREEN, ACCENT_GREEN_SOFT),
        MISSED("Missed", ERROR, ERROR_SOFT),
        REJECTED("Rejected", ERROR, ERROR_SOFT),
        EXEMPT("Exempt", WARNING, WARNING_SOFT)
    }

    data class HydrationSlotDisplay(
        val slot: HydrationSlot,
        val displayStatus: HydrationDisplayStatus,
        val windowRangeLabel: String,
        val deadlineLabel: String,
        val evidenceStatusLabel: String,
        val pointsLabel: String,
        val isCurrentHour: Boolean
    )

    fun formatSlotDeadline(hour: Int): String {
        val period = if (hour < 12) "AM" else "PM"
        val displayHour = if (hour % 12 == 0) 12 else hour % 12
        return "$displayHour:59 $period"
    }

    fun formatSlotRange(hour: Int): String {
        val start = HydrationManager.formatHourLabel(hour)
        val end = HydrationManager.formatHourLabel((hour + 1) % 24)
        return "$start – $end"
    }

    fun mapHydrationSlot(
        slot: HydrationSlot,
        currentHourIst: Int,
        draftForSlot: HydrationDraft? = null
    ): HydrationSlotDisplay {
        val displayStatus = when {
            slot.status == HydrationSlotStatus.ACCEPTED || slot.pointsAwarded > 0 -> HydrationDisplayStatus.APPROVED
            slot.status == HydrationSlotStatus.PENDING_VALIDATION -> HydrationDisplayStatus.SUBMITTED
            slot.status == HydrationSlotStatus.OPEN -> HydrationDisplayStatus.OPEN
            slot.status == HydrationSlotStatus.MISSED -> HydrationDisplayStatus.MISSED
            slot.status == HydrationSlotStatus.REJECTED -> HydrationDisplayStatus.REJECTED
            slot.status == HydrationSlotStatus.EXEMPT -> HydrationDisplayStatus.EXEMPT
            else -> HydrationDisplayStatus.UPCOMING
        }

        val hasBefore = draftForSlot != null && draftForSlot.slotId == slot.slotId && !draftForSlot.beforePath.isNullOrBlank()
        val hasAfter = draftForSlot != null && draftForSlot.slotId == slot.slotId && !draftForSlot.afterPath.isNullOrBlank()
        val evidenceLabel = when (displayStatus) {
            HydrationDisplayStatus.APPROVED -> "2/2 Verified"
            HydrationDisplayStatus.SUBMITTED -> "2/2 Awaiting AI"
            HydrationDisplayStatus.REJECTED -> "Retake Required"
            HydrationDisplayStatus.EXEMPT -> "Exempted"
            HydrationDisplayStatus.MISSED -> "No Evidence"
            HydrationDisplayStatus.OPEN, HydrationDisplayStatus.UPCOMING -> when {
                hasBefore && hasAfter -> "2/2 Ready to Submit"
                hasBefore -> "1/2 Before Captured"
                hasAfter -> "1/2 After Captured"
                else -> "0/2 Photos"
            }
        }

        val pointsLabel = when {
            slot.pointsAwarded > 0 -> "+${slot.pointsAwarded} pt"
            displayStatus == HydrationDisplayStatus.EXEMPT -> "Exempt"
            displayStatus == HydrationDisplayStatus.APPROVED -> "+1 pt"
            else -> "0 pt"
        }

        return HydrationSlotDisplay(
            slot = slot,
            displayStatus = displayStatus,
            windowRangeLabel = formatSlotRange(slot.hour),
            deadlineLabel = formatSlotDeadline(slot.hour),
            evidenceStatusLabel = evidenceLabel,
            pointsLabel = pointsLabel,
            isCurrentHour = slot.hour == currentHourIst
        )
    }

    // ── F. Mi Fitness & Sweatcoin Integration Extractors ──

    data class MiFitnessCardState(
        val isInstalled: Boolean,
        val installedVersion: String?,
        val connectionStatus: String,
        val lastSync: String,
        val activityDataStatus: String,
        val sleepDataStatus: String,
        val steps: Int?,
        val heartRateBpm: Int?,
        val restingHeartRateBpm: Int?,
        val activeCalories: Int?,
        val sleepDurationText: String?,
        val capturedSections: Int,
        val totalSections: Int,
        val gemmaStatus: String,
        val evidenceStatus: String,
        val pendingLocalCaptures: Int,
        val pendingPreviousDaysCaptures: Int = 0
    )

    fun isGemmaCompleted(status: String?): Boolean {
        val clean = status?.trim().orEmpty()
        return clean.equals("Complete", ignoreCase = true) ||
            clean.equals("COMPLETED", ignoreCase = true)
    }

    fun formatMinutesAsDuration(minutes: Int?): String? {
        if (minutes == null || minutes <= 0) return null
        val h = minutes / 60
        val m = minutes % 60
        return if (h > 0) "${h}h ${m}m" else "${m}m"
    }

    fun extractMiFitnessState(
        isInstalled: Boolean,
        installedVersion: String?,
        miFitnessReport: JSONObject?,
        syncData: JSONObject?,
        overviewData: JSONObject?,
        pendingLocalCaptures: Int,
        pendingPreviousDaysCaptures: Int = 0
    ): MiFitnessCardState {
        val checklist = miFitnessReport?.optJSONArray("checklist")
        val categories = DailyMiFitnessReportManager.CHECKLIST_CATEGORIES
        var captured = 0
        var sleepCaptured = false
        var activityCaptured = false

        for (i in 0 until (checklist?.length() ?: 0)) {
            val item = checklist?.optJSONObject(i) ?: continue
            val cat = item.optString("category")
            val status = item.optString("status")
            if (status == "CAPTURED") {
                captured++
                if (cat == "SLEEP_SUMMARY") sleepCaptured = true
                if (cat in setOf("DAILY_OVERVIEW", "STEPS", "ACTIVE_CALORIES", "TOTAL_CALORIES", "EXERCISE_HISTORY")) {
                    activityCaptured = true
                }
            }
        }

        val gemmaObj = miFitnessReport?.optJSONObject("gemma_analysis")
        val dailySummaryActivity = overviewData?.optJSONObject("daily_summary")?.optJSONObject("activity")
        val dailySummaryRecovery = overviewData?.optJSONObject("daily_summary")?.optJSONObject("recovery")
        val extracted = miFitnessReport?.optJSONObject("extracted_metrics")
            ?: gemmaObj
            ?: miFitnessReport?.optJSONObject("metrics")
            ?: overviewData?.optJSONObject("report")?.optJSONObject("mi_fitness")
            ?: overviewData?.optJSONObject("mi_fitness")

        val steps = firstPositiveInt(
            extracted, "steps", "daily_steps", "total_steps",
            fallbackObj = gemmaObj ?: miFitnessReport
        ) ?: dailySummaryActivity?.optJSONObject("steps")?.takeIf {
            it.optString("source").equals("MI_FITNESS", ignoreCase = true)
        }?.optInt("value", -1)?.takeIf { it > 0 }

        val heartRate = firstPositiveInt(
            extracted, "heart_rate_avg_bpm", "heart_rate", "avg_heart_rate", "average_heart_rate_bpm", "heart_rate_bpm",
            fallbackObj = gemmaObj ?: miFitnessReport
        ) ?: firstPositiveInt(dailySummaryRecovery, "average_heart_rate_bpm", "heart_rate_avg_bpm")

        val restingHr = firstPositiveInt(
            extracted, "resting_heart_rate_bpm", "resting_heart_rate", "rhr_bpm",
            fallbackObj = gemmaObj ?: miFitnessReport
        ) ?: firstPositiveInt(dailySummaryRecovery, "resting_heart_rate_bpm")

        val activeCal = firstPositiveInt(
            extracted, "active_calories", "calories_burned", "total_calories",
            fallbackObj = gemmaObj ?: miFitnessReport
        ) ?: dailySummaryActivity?.optJSONObject("active_calories_burned")?.takeIf {
            it.optString("source").equals("MI_FITNESS", ignoreCase = true)
        }?.optDouble("value", -1.0)?.takeIf { it > 0.0 }?.roundToInt()

        val sleepMins = firstPositiveInt(
            extracted, "sleep_duration_minutes", "sleep_minutes",
            fallbackObj = gemmaObj ?: miFitnessReport
        ) ?: firstPositiveInt(dailySummaryRecovery, "sleep_duration_minutes")?.takeIf { it > 0 }

        val sleepDuration = extracted?.optString("sleep_duration", "")
            ?.takeIf { it.isNotBlank() }
            ?: miFitnessReport?.optString("sleep_duration", "")?.takeIf { it.isNotBlank() }
            ?: formatMinutesAsDuration(sleepMins)

        val lastSync = miFitnessReport?.optString("submission_timestamp", "")?.takeIf { it.isNotBlank() && it != "null" }
            ?: miFitnessReport?.optString("updated_at", "")?.takeIf { it.isNotBlank() }
            ?: miFitnessReport?.optString("last_sync_at", "")?.takeIf { it.isNotBlank() }
            ?: syncData?.optString("last_sync_at", "")?.takeIf { it.isNotBlank() }
            ?: if (captured > 0) "Synced today" else "Not synced today"

        val gemmaStatus = miFitnessReport?.optString("gemma_status", "")
            ?.takeIf { it.isNotBlank() }
            ?: if (gemmaObj?.optBoolean("success", false) == true) "COMPLETED" else HealthCaptureAutomationEngine.gemmaStatus

        val connectionStatus = when {
            !isInstalled -> "Not Installed"
            captured > 0 -> "Connected · Active"
            else -> "Installed · Ready"
        }

        val activityStatus = when {
            steps != null || activeCal != null -> "Synced"
            activityCaptured -> "Captured"
            else -> "Pending"
        }
        val sleepStatus = when {
            sleepDuration != null -> sleepDuration
            sleepCaptured -> "Captured"
            else -> "Not captured"
        }

        val isCompleteGemma = isGemmaCompleted(gemmaStatus)
        val evidenceStatus = when {
            captured >= categories.size && isCompleteGemma -> "Verified ($captured/${categories.size})"
            captured >= categories.size -> "Complete ($captured/${categories.size})"
            captured > 0 && isCompleteGemma -> "Processed ($captured/${categories.size})"
            captured > 0 -> "In Progress ($captured/${categories.size})"
            pendingLocalCaptures > 0 -> "$pendingLocalCaptures Pending Today"
            pendingPreviousDaysCaptures > 0 -> "0 Today · $pendingPreviousDaysCaptures Prev-Day Pending"
            else -> "No Evidence Yet"
        }

        return MiFitnessCardState(
            isInstalled = isInstalled,
            installedVersion = installedVersion,
            connectionStatus = connectionStatus,
            lastSync = lastSync,
            activityDataStatus = activityStatus,
            sleepDataStatus = sleepStatus,
            steps = steps,
            heartRateBpm = heartRate,
            restingHeartRateBpm = restingHr,
            activeCalories = activeCal,
            sleepDurationText = sleepDuration,
            capturedSections = captured,
            totalSections = categories.size,
            gemmaStatus = gemmaStatus,
            evidenceStatus = evidenceStatus,
            pendingLocalCaptures = pendingLocalCaptures,
            pendingPreviousDaysCaptures = pendingPreviousDaysCaptures
        )
    }

    data class SweatcoinCardState(
        val isInstalled: Boolean,
        val installedVersion: String?,
        val connectionStatus: String,
        val lastSync: String,
        val dailySteps: Int?,
        val previousDaySteps: Int?,
        val deltaPct: Double?,
        val qualifiesForTenPercentBonus: Boolean,
        val bonusPointsAwarded: Int,
        val comparisonSummary: String,
        val capturedSections: Int,
        val totalSections: Int,
        val gemmaStatus: String,
        val evidenceStatus: String,
        val pendingLocalCaptures: Int,
        val pendingPreviousDaysCaptures: Int = 0
    )

    fun extractSweatcoinState(
        isInstalled: Boolean,
        installedVersion: String?,
        sweatcoinReport: JSONObject?,
        overviewData: JSONObject?,
        pendingLocalCaptures: Int,
        pendingPreviousDaysCaptures: Int = 0
    ): SweatcoinCardState {
        val checklist = sweatcoinReport?.optJSONArray("checklist")
        val categories = HealthAppRegistry.SupportedHealthApp.SWEATCOIN.categories
        var captured = 0
        for (i in 0 until (checklist?.length() ?: 0)) {
            if (checklist?.optJSONObject(i)?.optString("status") == "CAPTURED") {
                captured++
            }
        }

        val gemmaObj = sweatcoinReport?.optJSONObject("gemma_analysis")
        val swComp = overviewData?.optJSONObject("daily_summary")
            ?.optJSONObject("activity")
            ?.optJSONObject("sweatcoin_comparison")
        val extracted = sweatcoinReport?.optJSONObject("extracted_metrics")
            ?: gemmaObj
            ?: sweatcoinReport?.optJSONObject("metrics")
            ?: overviewData?.optJSONObject("report")?.optJSONObject("sweatcoin")
            ?: overviewData?.optJSONObject("sweatcoin")

        val todaySteps = firstPositiveInt(
            extracted, "daily_steps", "verified_steps", "steps", "today_steps",
            fallbackObj = gemmaObj ?: sweatcoinReport
        ) ?: firstPositiveInt(swComp, "today_steps")
        val prevSteps = firstPositiveInt(
            extracted, "previous_day_steps", "yesterday_steps", "prev_steps",
            fallbackObj = gemmaObj ?: sweatcoinReport
        ) ?: firstPositiveInt(swComp, "yesterday_steps")

        val deltaPct: Double? = when {
            todaySteps != null && prevSteps != null && prevSteps > 0 -> {
                ((todaySteps - prevSteps).toDouble() / prevSteps.toDouble()) * 100.0
            }
            extracted?.has("steps_delta_pct") == true -> extracted.optDouble("steps_delta_pct")
            sweatcoinReport?.has("steps_delta_pct") == true -> sweatcoinReport.optDouble("steps_delta_pct")
            swComp != null && swComp.has("delta_percentage") && !swComp.isNull("delta_percentage") ->
                swComp.optDouble("delta_percentage")
            else -> null
        }

        val qualifiesBonus = (deltaPct != null && deltaPct > 10.0) ||
            (extracted?.optBoolean("bonus_qualified", false) == true) ||
            (sweatcoinReport?.optBoolean("bonus_qualified", false) == true) ||
            (swComp?.optBoolean("bonus_eligible", false) == true)

        val bonusAwarded = firstPositiveInt(
            extracted, "bonus_points_awarded", "bonus_points",
            fallbackObj = sweatcoinReport ?: swComp
        ) ?: 0

        val comparisonSummary = when {
            todaySteps != null && prevSteps != null && deltaPct != null -> {
                val sign = if (deltaPct >= 0) "+" else ""
                val pctStr = String.format(Locale.US, "%s%.1f%%", sign, deltaPct)
                if (qualifiesBonus) {
                    "$pctStr vs yesterday ($prevSteps) • Eligible for +5 pt bonus"
                } else {
                    "$pctStr vs yesterday ($prevSteps) • >10% unlocks +5 pts"
                }
            }
            todaySteps != null -> "Today: $todaySteps steps • Need >10% over previous day for +5 pts"
            else -> "Previous-day comparison pending evidence (>10% increase = +5 pts)"
        }

        val lastSync = sweatcoinReport?.optString("submission_timestamp", "")?.takeIf { it.isNotBlank() && it != "null" }
            ?: sweatcoinReport?.optString("updated_at", "")?.takeIf { it.isNotBlank() }
            ?: sweatcoinReport?.optString("last_sync_at", "")?.takeIf { it.isNotBlank() }
            ?: if (captured > 0) "Synced today" else "Not synced today"

        val gemmaStatus = sweatcoinReport?.optString("gemma_status", "")
            ?.takeIf { it.isNotBlank() }
            ?: if (gemmaObj?.optBoolean("success", false) == true) "COMPLETED"
            else if (sweatcoinReport?.optBoolean("analyzed", false) == true) "Complete" else "Pending"

        val connectionStatus = when {
            !isInstalled -> "Not Installed"
            captured > 0 -> "Connected · Active"
            else -> "Installed · Ready"
        }

        val isCompleteGemma = isGemmaCompleted(gemmaStatus)
        val evidenceStatus = when {
            captured >= categories.size && isCompleteGemma -> "Verified ($captured/${categories.size})"
            captured >= categories.size -> "Complete ($captured/${categories.size})"
            captured > 0 && isCompleteGemma -> "Processed ($captured/${categories.size})"
            captured > 0 -> "In Progress ($captured/${categories.size})"
            pendingLocalCaptures > 0 -> "$pendingLocalCaptures Pending Today"
            pendingPreviousDaysCaptures > 0 -> "0 Today · $pendingPreviousDaysCaptures Prev-Day Pending"
            else -> "No Evidence Yet"
        }

        return SweatcoinCardState(
            isInstalled = isInstalled,
            installedVersion = installedVersion,
            connectionStatus = connectionStatus,
            lastSync = lastSync,
            dailySteps = todaySteps,
            previousDaySteps = prevSteps,
            deltaPct = deltaPct,
            qualifiesForTenPercentBonus = qualifiesBonus,
            bonusPointsAwarded = bonusAwarded,
            comparisonSummary = comparisonSummary,
            capturedSections = captured,
            totalSections = categories.size,
            gemmaStatus = gemmaStatus,
            evidenceStatus = evidenceStatus,
            pendingLocalCaptures = pendingLocalCaptures,
            pendingPreviousDaysCaptures = pendingPreviousDaysCaptures
        )
    }

    private fun firstPositiveInt(primary: JSONObject?, vararg keys: String, fallbackObj: JSONObject? = null): Int? {
        for (k in keys) {
            if (primary != null && primary.has(k) && !primary.isNull(k)) {
                val v = primary.optInt(k, -1)
                if (v >= 0) return v
            }
            if (fallbackObj != null && fallbackObj.has(k) && !fallbackObj.isNull(k)) {
                val v = fallbackObj.optInt(k, -1)
                if (v >= 0) return v
            }
        }
        return null
    }

    // ── G & H. Calorie, Nutrition & Mandatory Daily Meals (Zero Double-Counting) ──

    data class DishNutritionExtract(
        val dishId: String,
        val mealSlot: String,
        val dishName: String,
        val calLow: Double,
        val calHigh: Double,
        val proteinMid: Double,
        val carbsMid: Double,
        val fatMid: Double,
        val fiberMid: Double,
        val photoCount: Int,
        val isAnalyzed: Boolean,
        val isConfirmed: Boolean,
        val isManualText: Boolean,
        val rawDish: JSONObject
    )

    data class MealNutritionSummary(
        val slotKey: String,
        val title: String,
        val defaultTimeWindow: String,
        val status: String,
        val isSkipped: Boolean,
        val skipReason: String?,
        val dishes: List<DishNutritionExtract>,
        val calLow: Double,
        val calHigh: Double,
        val proteinMid: Double,
        val carbsMid: Double,
        val fatMid: Double,
        val fiberMid: Double,
        val capturedPhotos: Int,
        val requiredPhotos: Int
    ) {
        val dishCount: Int get() = dishes.size
        val averageCalories: Int get() = ((calLow + calHigh) / 2.0).roundToInt()
        val calorieLabel: String
            get() = when {
                calLow <= 0.0 && calHigh <= 0.0 -> "—"
                calLow.roundToInt() == calHigh.roundToInt() -> "${calLow.roundToInt()} kcal"
                else -> "${calLow.roundToInt()}–${calHigh.roundToInt()} kcal"
            }
    }

    data class NutritionSummaryState(
        val totalCalLow: Double,
        val totalCalHigh: Double,
        val totalProtein: Double,
        val totalCarbs: Double,
        val totalFat: Double,
        val totalFiber: Double,
        val breakfast: MealNutritionSummary,
        val lunch: MealNutritionSummary,
        val dinner: MealNutritionSummary,
        val aiEstimationStatus: String,
        val totalDishes: Int,
        val analyzedDishes: Int,
        val snacks: MealNutritionSummary = MealNutritionSummary(
            slotKey = "SNACKS",
            title = "Snacks",
            defaultTimeWindow = "Anytime",
            status = "PENDING",
            isSkipped = false,
            skipReason = null,
            dishes = emptyList(),
            calLow = 0.0,
            calHigh = 0.0,
            proteinMid = 0.0,
            carbsMid = 0.0,
            fatMid = 0.0,
            fiberMid = 0.0,
            capturedPhotos = 0,
            requiredPhotos = 0
        )
    ) {
        val averageCalories: Int get() = ((totalCalLow + totalCalHigh) / 2.0).roundToInt()
        val totalCaloriesLabel: String
            get() = when {
                totalCalLow <= 0.0 && totalCalHigh <= 0.0 -> "0 kcal"
                totalCalLow.roundToInt() == totalCalHigh.roundToInt() -> "${totalCalLow.roundToInt()} kcal"
                else -> "${totalCalLow.roundToInt()} – ${totalCalHigh.roundToInt()} kcal"
            }
    }

    /**
     * Deduplicates dishes by `dish_id` across every meal slot so dish edits, corrections,
     * and Gemma reanalyses can never double-count calories or macros.
     */
    fun computeNutritionSummary(journalData: JSONObject?): NutritionSummaryState {
        val jnObj = journalData?.optJSONObject("journal")
        val wrappedMeals = jnObj?.optJSONObject("meals")
        val rootMeals = journalData?.optJSONObject("meals")

        val breakfast = buildMealSummary(
            "BREAKFAST", "Breakfast", "07:00 – 10:30 AM",
            wrappedMeals?.optJSONObject("BREAKFAST"),
            rootMeals?.optJSONObject("BREAKFAST")
        )
        val lunch = buildMealSummary(
            "LUNCH", "Lunch", "12:00 – 03:00 PM",
            wrappedMeals?.optJSONObject("LUNCH"),
            rootMeals?.optJSONObject("LUNCH")
        )
        val dinner = buildMealSummary(
            "DINNER", "Dinner", "07:00 – 10:00 PM",
            wrappedMeals?.optJSONObject("DINNER"),
            rootMeals?.optJSONObject("DINNER")
        )
        val snacks = buildMealSummary(
            "SNACKS", "Snacks", "Anytime",
            wrappedMeals?.optJSONObject("SNACKS") ?: wrappedMeals?.optJSONObject("SNACK"),
            rootMeals?.optJSONObject("SNACKS") ?: rootMeals?.optJSONObject("SNACK")
        )

        val meals = listOf(breakfast, lunch, dinner, snacks)
        val totalDishes = meals.sumOf { it.dishCount }
        val analyzedDishes = meals.sumOf { m -> m.dishes.count { it.isAnalyzed } }
        val confirmedDishes = meals.sumOf { m -> m.dishes.count { it.isConfirmed } }
        val manualOnlyDishes = meals.sumOf { m -> m.dishes.count { it.isManualText } }

        // Sum deduplicated meals directly whenever dishes are present so edits/reanalyses never double-count
        val sumCalLow = meals.sumOf { it.calLow }
        val sumCalHigh = meals.sumOf { it.calHigh }
        val sumProt = meals.sumOf { it.proteinMid }
        val sumCarbs = meals.sumOf { it.carbsMid }
        val sumFat = meals.sumOf { it.fatMid }
        val sumFiber = meals.sumOf { it.fiberMid }

        val serverTotals = jnObj?.optJSONObject("daily_totals")
            ?: journalData?.optJSONObject("daily_totals")
        val useServerFallback = totalDishes == 0 && serverTotals != null

        val calLow = if (useServerFallback) serverTotals.optDouble("calories_low", 0.0) else sumCalLow
        val calHigh = if (useServerFallback) serverTotals.optDouble("calories_high", 0.0) else sumCalHigh
        val protein = if (useServerFallback) serverTotals.optDouble("protein_mid", 0.0) else sumProt
        val carbs = if (useServerFallback) serverTotals.optDouble("carbs_mid", 0.0) else sumCarbs
        val fat = if (useServerFallback) serverTotals.optDouble("fat_mid", 0.0) else sumFat
        val fiber = if (useServerFallback) serverTotals.optDouble("fiber_mid", 0.0) else sumFiber

        val aiStatus = when {
            totalDishes == 0 -> "No Meals Logged"
            confirmedDishes == totalDishes -> "All Confirmed"
            analyzedDishes == totalDishes -> "AI Estimated ($analyzedDishes/$totalDishes)"
            analyzedDishes > 0 -> "Partial AI ($analyzedDishes/$totalDishes)"
            manualOnlyDishes == totalDishes -> "Catalogue Estimated"
            else -> "Awaiting AI Analysis"
        }

        return NutritionSummaryState(
            totalCalLow = calLow,
            totalCalHigh = calHigh,
            totalProtein = protein,
            totalCarbs = carbs,
            totalFat = fat,
            totalFiber = fiber,
            breakfast = breakfast,
            lunch = lunch,
            dinner = dinner,
            aiEstimationStatus = aiStatus,
            totalDishes = totalDishes,
            analyzedDishes = analyzedDishes,
            snacks = snacks
        )
    }

    private fun buildMealSummary(
        slotKey: String,
        title: String,
        defaultWindow: String,
        wrappedSlotObj: JSONObject?,
        rootSlotObj: JSONObject?
    ): MealNutritionSummary {
        val primarySlotObj = wrappedSlotObj ?: rootSlotObj
        val status = primarySlotObj?.optString("status", "PENDING")?.ifBlank { "PENDING" } ?: "PENDING"
        val isSkipped = status.equals("SKIPPED_WITH_REASON", ignoreCase = true) ||
            status.equals("SKIPPED", ignoreCase = true)
        val skipReason = primarySlotObj?.optString("skip_reason", "")?.takeIf { it.isNotBlank() }

        val deduped = LinkedHashMap<String, DishNutritionExtract>()

        fun ingestSlot(slotObj: JSONObject?) {
            val rawDishes = slotObj?.optJSONArray("dishes") ?: return
            for (i in 0 until rawDishes.length()) {
                val d = rawDishes.optJSONObject(i) ?: continue
                val dishId = d.optString("dish_id").ifBlank { "${slotKey}_idx_$i" }
                val extracted = extractDishNutrition(slotKey, dishId, d)
                // Keep latest entry for the same dish_id (prevents double-counting on reanalysis/correction)
                deduped[dishId] = extracted
            }
        }

        ingestSlot(wrappedSlotObj)
        ingestSlot(rootSlotObj)

        val list = deduped.values.toList()
        val photoReqDishes = list.filter { !it.isManualText }
        val capturedPhotos = photoReqDishes.sumOf { it.photoCount.coerceAtMost(3) }
        val requiredPhotos = photoReqDishes.size * 3

        val resolvedStatus = when {
            isSkipped -> "SKIPPED"
            list.isEmpty() -> status
            list.all { it.isConfirmed } -> "CONFIRMED"
            list.any { it.isAnalyzed } -> "ANALYZED"
            else -> if (status == "PENDING") "LOGGED" else status
        }

        return MealNutritionSummary(
            slotKey = slotKey,
            title = title,
            defaultTimeWindow = defaultWindow,
            status = resolvedStatus,
            isSkipped = isSkipped,
            skipReason = skipReason,
            dishes = list,
            calLow = list.sumOf { it.calLow },
            calHigh = list.sumOf { it.calHigh },
            proteinMid = list.sumOf { it.proteinMid },
            carbsMid = list.sumOf { it.carbsMid },
            fatMid = list.sumOf { it.fatMid },
            fiberMid = list.sumOf { it.fiberMid },
            capturedPhotos = capturedPhotos,
            requiredPhotos = requiredPhotos
        )
    }

    fun extractDishNutrition(slotKey: String, dishId: String, dish: JSONObject): DishNutritionExtract {
        val regMethod = dish.optString("registration_method", DietLocalStore.REG_METHOD_IMAGE_AI)
        val isManual = regMethod == DietLocalStore.REG_METHOD_MANUAL_TEXT

        val displayName = dish.optString("confirmed_dish_name").ifBlank {
            dish.optString("user_corrected_dish_name").ifBlank {
                dish.optString("dish_name").ifBlank {
                    dish.optString("ai_identified_dish_name").ifBlank { "Unnamed Dish" }
                }
            }
        }

        val analysis = dish.optJSONObject("corrected_ai_result")
            ?: dish.optJSONObject("gemini_analysis")
            ?: dish.optJSONObject("original_ai_result")

        val localNutr = analysis?.optJSONObject("nutrition")
        val localCal = localNutr?.optJSONObject("calories_kcal")

        val calLow = dish.optDouble("corrected_calories_low", Double.NaN).takeIf { !it.isNaN() && it > 0 }
            ?: analysis?.optJSONObject("calories_range")?.optDouble("low", Double.NaN)?.takeIf { !it.isNaN() && it > 0 }
            ?: localCal?.optDouble("minimum", Double.NaN)?.takeIf { !it.isNaN() && it > 0 }
            ?: localCal?.optDouble("low", Double.NaN)?.takeIf { !it.isNaN() && it > 0 }
            ?: 0.0
        val calHigh = dish.optDouble("corrected_calories_high", Double.NaN).takeIf { !it.isNaN() && it > 0 }
            ?: analysis?.optJSONObject("calories_range")?.optDouble("high", Double.NaN)?.takeIf { !it.isNaN() && it > 0 }
            ?: localCal?.optDouble("maximum", Double.NaN)?.takeIf { !it.isNaN() && it > 0 }
            ?: localCal?.optDouble("high", Double.NaN)?.takeIf { !it.isNaN() && it > 0 }
            ?: calLow

        val macros = analysis?.optJSONObject("macros_grams")
        val prot = extractMacroGrams(macros, "protein", localNutr, "protein_grams", "protein_g")
        val carbs = extractMacroGrams(macros, "carbs", localNutr, "carbohydrates_grams", "carbohydrates_g")
        val fat = extractMacroGrams(macros, "fat", localNutr, "fat_grams", "fat_g")
        val fiber = extractMacroGrams(macros, "fiber", localNutr, "fiber_grams", "fiber_g", "fibre_g")

        val photosArr = dish.optJSONArray("photos")
        val uniqueAngles = mutableSetOf<String>()
        if (photosArr != null) {
            for (i in 0 until photosArr.length()) {
                val angle = photosArr.optJSONObject(i)?.optString("view_angle")
                if (!angle.isNullOrBlank()) uniqueAngles.add(angle)
            }
        }

        val isConfirmed = dish.optBoolean("confirmed_by_user", false) ||
            dish.optString("confirmation_status", "").equals("CONFIRMED", ignoreCase = true)
        val isAnalyzed = analysis != null && (calLow > 0.0 || calHigh > 0.0 || analysis.optString("dish_name").isNotBlank())

        return DishNutritionExtract(
            dishId = dishId,
            mealSlot = slotKey,
            dishName = displayName,
            calLow = calLow,
            calHigh = calHigh,
            proteinMid = prot,
            carbsMid = carbs,
            fatMid = fat,
            fiberMid = fiber,
            photoCount = uniqueAngles.size,
            isAnalyzed = isAnalyzed,
            isConfirmed = isConfirmed,
            isManualText = isManual,
            rawDish = dish
        )
    }

    private fun extractMacroGrams(
        macros: JSONObject?,
        macroKey: String,
        localNutr: JSONObject?,
        gramsObjKey: String,
        vararg scalarOrObjKeys: String
    ): Double {
        val fromMacroObj = macroMid(macros?.optJSONObject(macroKey) ?: localNutr?.optJSONObject(gramsObjKey))
        if (fromMacroObj > 0.0) return fromMacroObj
        for (k in scalarOrObjKeys) {
            val fromObj = macroMid(localNutr?.optJSONObject(k))
            if (fromObj > 0.0) return fromObj
            val scalar = localNutr?.optDouble(k, Double.NaN)
            if (scalar != null && !scalar.isNaN() && scalar > 0.0) return scalar
        }
        return 0.0
    }

    private fun macroMid(range: JSONObject?): Double {
        if (range == null) return 0.0
        val low = range.optDouble("low", range.optDouble("minimum", 0.0))
        val high = range.optDouble("high", range.optDouble("maximum", low))
        return (low + high) / 2.0
    }

    // ── I. Gym & Workout Section State ──

    data class GymSectionState(
        val status: String,
        val statusLabel: String,
        val hasWorkout: Boolean,
        val durationMinutes: Int,
        val activeCalories: Int,
        val workoutCount: Int,
        val workoutEvidenceLabel: String,
        val scheduledRequirement: String,
        val integrationStatus: String,
        val pointsOrHeartsImpact: String?,
        val hasPenalty: Boolean
    )

    fun extractGymState(gymData: JSONObject?, overviewData: JSONObject?): GymSectionState {
        val gymObj = gymData?.optJSONObject("gym") ?: JSONObject()
        val hasWorkout = gymObj.optBoolean("has_gym_activity", false)
        val status = gymObj.optString("commitment_status", "NO_SESSION").ifBlank { "NO_SESSION" }
        val durationMins = gymObj.optInt("total_duration_minutes", 0)
        val activeCal = gymObj.optInt("total_active_calories", 0)
        val workoutsArr = gymObj.optJSONArray("workouts") ?: gymObj.optJSONArray("exercises")
        val workoutCount = workoutsArr?.length() ?: if (hasWorkout || durationMins > 0) 1 else 0

        val heartDeduction = gymObj.optInt("hearts_deducted", 0)
            .takeIf { it > 0 }
            ?: gymObj.optInt("heart_deduction", 0)
        val pointsDelta = gymObj.optInt("points_awarded", 0)
        val pointsPenalty = gymObj.optInt("points_deducted", 0)

        val statusLabel = status.replace("_", " ")
        val evidenceLabel = when {
            status in setOf("EVIDENCE_VERIFIED", "VERIFIED", "APPROVED") -> "Workout evidence verified ($workoutCount logged)"
            hasWorkout || durationMins > 0 -> "$workoutCount workout(s) logged • $durationMins min • $activeCal kcal"
            status == "FAILED_NO_EVIDENCE" -> "Missing required gym evidence"
            status == "GYM_ACTIVE" -> "Gym session active — evidence required"
            else -> "No workout evidence logged today"
        }

        val scheduledRequirement = gymObj.optString("scheduled_requirement", "").ifBlank {
            if (status == "GYM_ACTIVE" || status == "EVIDENCE_PENDING") {
                "Mandatory workout log & evidence enforced during active Gym Mode"
            } else {
                "Log sets, reps, duration & active calories on scheduled gym days"
            }
        }

        val integrationStatus = overviewData?.optJSONObject("report")
            ?.optString("gym_integration_status", "")
            ?.takeIf { it.isNotBlank() }
            ?: if (hasWorkout || durationMins > 0) "Synced with Diet & Activity Goal" else "Ready to log"

        val impact = when {
            heartDeduction > 0 -> "-$heartDeduction heart(s) deducted for missing gym evidence"
            pointsPenalty > 0 -> "-$pointsPenalty pts deducted"
            pointsDelta > 0 -> "+$pointsDelta pts awarded for verified workout"
            status == "FAILED_NO_EVIDENCE" -> "Heart/point deduction applies when Gym Mode has no evidence"
            else -> null
        }

        return GymSectionState(
            status = status,
            statusLabel = statusLabel,
            hasWorkout = hasWorkout || durationMins > 0,
            durationMinutes = durationMins,
            activeCalories = activeCal,
            workoutCount = workoutCount,
            workoutEvidenceLabel = evidenceLabel,
            scheduledRequirement = scheduledRequirement,
            integrationStatus = integrationStatus,
            pointsOrHeartsImpact = impact,
            hasPenalty = heartDeduction > 0 || pointsPenalty > 0 || status == "FAILED_NO_EVIDENCE"
        )
    }

    // ── J. Unified Evidence History Filtering & Aggregation ──

    enum class EvidenceCategoryFilter(val label: String) {
        ALL("All"),
        HYDRATION("Hydration"),
        MI_FITNESS("Mi Fitness"),
        SWEATCOIN("Sweatcoin"),
        BREAKFAST("Breakfast"),
        LUNCH("Lunch"),
        DINNER("Dinner"),
        GYM("Gym")
    }

    data class UnifiedEvidenceItem(
        val id: String,
        val category: EvidenceCategoryFilter,
        val title: String,
        val subtitle: String,
        val statusLabel: String,
        val statusColorHex: String,
        val timestampMs: Long,
        val timestampDisplay: String,
        val primaryPhotoPath: String? = null,
        val secondaryPhotoPath: String? = null,
        val pointsText: String? = null,
        val captureFileName: String? = null,
        val evidenceSubmissionId: String? = null,
        val captureDateIso: String? = null,
        val isFromToday: Boolean = true,
        val isPendingUpload: Boolean = false,
        val dateReconciliationRequired: Boolean = false
    )

    fun filterEvidenceItems(
        items: List<UnifiedEvidenceItem>,
        filter: EvidenceCategoryFilter
    ): List<UnifiedEvidenceItem> {
        if (filter == EvidenceCategoryFilter.ALL) return items
        return items.filter { it.category == filter }
    }

    fun collectUnifiedEvidenceItems(
        context: Context,
        db: StrictRecordsLocalDb,
        journalData: JSONObject?,
        gymData: JSONObject?
    ): List<UnifiedEvidenceItem> {
        val result = mutableListOf<UnifiedEvidenceItem>()
        val timeFmt = SimpleDateFormat("dd MMM, hh:mm a", Locale.US)
        val todayIso = HealthEyeCycleManager.localDateIso()

        // 1. Hydration submissions from local SQLite
        try {
            val sdb = db.readableDatabase
            sdb.rawQuery(
                "SELECT submission_id, hour, status, points_awarded, before_photo_path, after_photo_path, gemma_response_json, created_at FROM hydration_submissions ORDER BY created_at DESC LIMIT 40",
                null
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val subId = cursor.getString(0) ?: continue
                    val hr = cursor.getInt(1)
                    val st = cursor.getString(2) ?: "NEEDS_REVIEW"
                    val pts = cursor.getInt(3)
                    val bPath = cursor.getString(4)
                    val aPath = cursor.getString(5)
                    val gemmaRaw = cursor.getString(6) ?: ""
                    val createdMs = cursor.getString(7)?.toLongOrNull() ?: System.currentTimeMillis()
                    val explanation = try {
                        if (gemmaRaw.isNotBlank()) JSONObject(gemmaRaw).optString("explanation", "") else ""
                    } catch (_: Exception) { "" }

                    val (label, col) = when (st.uppercase(Locale.US)) {
                        "APPROVED", "ACCEPTED" -> "Approved" to ACCENT_GREEN
                        "REJECTED" -> "Rejected" to ERROR
                        else -> "Needs Review" to WARNING
                    }
                    result.add(
                        UnifiedEvidenceItem(
                            id = "hyd_$subId",
                            category = EvidenceCategoryFilter.HYDRATION,
                            title = "Water Intake · ${HydrationManager.formatHourLabel(hr)}",
                            subtitle = explanation.ifBlank { "Before & after water evidence captured" },
                            statusLabel = label,
                            statusColorHex = col,
                            timestampMs = createdMs,
                            timestampDisplay = timeFmt.format(Date(createdMs)),
                            primaryPhotoPath = bPath?.takeIf { File(it).exists() },
                            secondaryPhotoPath = aPath?.takeIf { File(it).exists() },
                            pointsText = if (pts > 0) "+$pts pt" else null
                        )
                    )
                }
            }
        } catch (_: Exception) {
            // Hydration table may not have rows yet
        }

        // 2. Mi Fitness & Sweatcoin saved captures (deduplicated against persistent queue)
        val seenCaptureHashes = HashSet<String>()
        try {
            val captures = HealthCaptureUploadManager.getAllCaptures(context)
            for (cap in captures) {
                if (cap.sha256.isNotBlank()) seenCaptureHashes.add(cap.sha256)
                if (cap.sourceApp != "MI_FITNESS" && cap.sourceApp != "SWEATCOIN") continue
                if (cap.meta.optString("ignored_reason").isNotBlank()) continue
                val filterCat = if (cap.sourceApp.equals("SWEATCOIN", ignoreCase = true)) {
                    EvidenceCategoryFilter.SWEATCOIN
                } else {
                    EvidenceCategoryFilter.MI_FITNESS
                }
                val sectionName = cap.category?.replace("_", " ") ?: "Dashboard Screenshot"
                val fromToday = cap.isCapturedOnDate(todayIso)
                val dateLabel = cap.captureDateDisplay
                val statusLabel = when {
                    cap.isUploaded -> "Synced"
                    cap.isDateReconciliationRequired -> HealthEyeCycleManager.DATE_RECONCILIATION_REQUIRED
                    fromToday -> "Pending Today"
                    else -> "Prev-Day Pending ($dateLabel)"
                }
                result.add(
                    UnifiedEvidenceItem(
                        id = "cap_${cap.file.name}",
                        category = filterCat,
                        title = "${filterCat.label} · $sectionName",
                        subtitle = "${cap.sizeKb} KB · Captured: $dateLabel · ${if (cap.isUploaded) "Uploaded to backend" else "Awaiting upload"}",
                        statusLabel = statusLabel,
                        statusColorHex = if (cap.isUploaded) ACCENT_GREEN else WARNING,
                        timestampMs = cap.timestamp,
                        timestampDisplay = cap.displayDate,
                        primaryPhotoPath = cap.file.absolutePath.takeIf { cap.file.exists() },
                        captureFileName = cap.file.name,
                        captureDateIso = cap.captureDateIso,
                        isFromToday = fromToday,
                        isPendingUpload = !cap.isUploaded,
                        dateReconciliationRequired = cap.isDateReconciliationRequired
                    )
                )
            }
        } catch (_: Exception) {}

        // 3. Meals (Breakfast, Lunch, Dinner) from journalData
        val nutrition = computeNutritionSummary(journalData)
        val mealPairs = listOf(
            nutrition.breakfast to EvidenceCategoryFilter.BREAKFAST,
            nutrition.lunch to EvidenceCategoryFilter.LUNCH,
            nutrition.dinner to EvidenceCategoryFilter.DINNER
        )
        for ((meal, filterCat) in mealPairs) {
            for (dish in meal.dishes) {
                val photos = dish.rawDish.optJSONArray("photos")
                var firstPath: String? = null
                var secondPath: String? = null
                var capturedAt = System.currentTimeMillis()
                if (photos != null) {
                    for (i in 0 until photos.length()) {
                        val p = photos.optJSONObject(i) ?: continue
                        val fp = p.optString("file_path").takeIf { it.isNotBlank() && File(it).exists() }
                        if (fp != null) {
                            if (firstPath == null) firstPath = fp else if (secondPath == null) secondPath = fp
                        }
                        val ts = p.optLong("captured_at", 0L)
                        if (ts > 0L) capturedAt = ts
                    }
                }
                val (stLabel, stColor) = when {
                    dish.isConfirmed -> "Confirmed" to ACCENT_GREEN
                    dish.isAnalyzed -> "AI Analyzed" to WATER_BLUE
                    dish.photoCount >= 3 -> "3/3 Photos Ready" to WARNING
                    dish.isManualText -> "Manual Entry" to TEXT_SECONDARY
                    else -> "${dish.photoCount}/3 Photos" to WARNING
                }
                val calInfo = if (dish.calLow > 0 || dish.calHigh > 0) {
                    "${dish.calLow.roundToInt()}–${dish.calHigh.roundToInt()} kcal"
                } else {
                    "Calories pending"
                }
                result.add(
                    UnifiedEvidenceItem(
                        id = "meal_${dish.dishId}",
                        category = filterCat,
                        title = "${meal.title} · ${dish.dishName}",
                        subtitle = "$calInfo · ${if (dish.isManualText) "Catalogue entry" else "${dish.photoCount}/3 views captured"}",
                        statusLabel = stLabel,
                        statusColorHex = stColor,
                        timestampMs = capturedAt,
                        timestampDisplay = timeFmt.format(Date(capturedAt)),
                        primaryPhotoPath = firstPath,
                        secondaryPhotoPath = secondPath
                    )
                )
            }
        }

        // 4. Gym workouts & proof submissions
        val gymState = extractGymState(gymData, null)
        val gymObj = gymData?.optJSONObject("gym")
        val workoutsArr = gymObj?.optJSONArray("workouts") ?: gymObj?.optJSONArray("exercises")
        if (workoutsArr != null && workoutsArr.length() > 0) {
            for (i in 0 until workoutsArr.length()) {
                val w = workoutsArr.optJSONObject(i) ?: continue
                val exName = w.optString("exercise_name", "Gym Workout").ifBlank { "Gym Workout" }
                val dur = w.optInt("duration_minutes", w.optInt("duration_mins", 0))
                val cal = w.optInt("active_calories", 0)
                val ts = w.optLong("created_at_ms", System.currentTimeMillis() - i * 1000L)
                result.add(
                    UnifiedEvidenceItem(
                        id = "gym_w_$i",
                        category = EvidenceCategoryFilter.GYM,
                        title = "Gym · $exName",
                        subtitle = "${dur} min · ${cal} kcal · ${gymState.statusLabel}",
                        statusLabel = if (gymState.status in setOf("EVIDENCE_VERIFIED", "VERIFIED", "APPROVED")) "Verified" else "Logged",
                        statusColorHex = if (gymState.hasPenalty) ERROR else ACCENT_GREEN,
                        timestampMs = ts,
                        timestampDisplay = timeFmt.format(Date(ts))
                    )
                )
            }
        } else if (gymState.hasWorkout) {
            val now = System.currentTimeMillis()
            result.add(
                UnifiedEvidenceItem(
                    id = "gym_today",
                    category = EvidenceCategoryFilter.GYM,
                    title = "Gym Session · Today",
                    subtitle = gymState.workoutEvidenceLabel,
                    statusLabel = gymState.statusLabel,
                    statusColorHex = if (gymState.hasPenalty) ERROR else ACCENT_GREEN,
                    timestampMs = now,
                    timestampDisplay = timeFmt.format(Date(now))
                )
            )
        }

        // Also include relevant records from EvidenceProcessingManager (e.g. Gym / Health / Hydration proof records)
        try {
            val tracked = EvidenceProcessingManager.getAllEvidenceRecords(context)
            for (rec in tracked) {
                if (rec.sha256Checksum.isNotBlank() && seenCaptureHashes.contains(rec.sha256Checksum)) {
                    continue
                }
                val catUpper = "${rec.category}_${rec.taskType}".uppercase(Locale.US)
                val mapped = when {
                    catUpper.contains("GYM") || catUpper.contains("WORKOUT") -> EvidenceCategoryFilter.GYM
                    catUpper.contains("SWEAT") -> EvidenceCategoryFilter.SWEATCOIN
                    catUpper.contains("MI_FIT") || catUpper.contains("MIFIT") -> EvidenceCategoryFilter.MI_FITNESS
                    else -> null
                } ?: continue
                val (stLabel, stColor) = when (rec.state) {
                    EvidenceProcessingManager.States.POINTS_CREDITED,
                    EvidenceProcessingManager.States.VALIDATION_COMPLETED -> "Approved" to ACCENT_GREEN
                    EvidenceProcessingManager.States.REJECTED -> "Rejected" to ERROR
                    EvidenceProcessingManager.States.NEEDS_REVIEW -> "Needs Review" to WARNING
                    else -> rec.state.replace("_", " ") to WATER_BLUE
                }
                result.add(
                    UnifiedEvidenceItem(
                        id = "epm_${rec.submissionId}",
                        category = mapped,
                        title = "${mapped.label} · ${rec.taskType}",
                        subtitle = rec.aiReason.ifBlank { "${rec.fileSize / 1024} KB · ${rec.date}" },
                        statusLabel = stLabel,
                        statusColorHex = stColor,
                        timestampMs = System.currentTimeMillis(),
                        timestampDisplay = rec.createdAt.ifBlank { rec.date },
                        pointsText = if (rec.pointsAwarded > 0) "+${rec.pointsAwarded} pts" else null,
                        evidenceSubmissionId = rec.submissionId
                    )
                )
            }
        } catch (_: Exception) {}

        return result.sortedByDescending { it.timestampMs }
    }
}
