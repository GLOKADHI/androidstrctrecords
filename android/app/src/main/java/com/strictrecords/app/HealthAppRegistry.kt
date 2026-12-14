@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject

/**
 * Supported Health Application Registry.
 *
 * StrictRecords strictly supports exactly TWO predefined external health evidence applications:
 * 1. Mi Fitness (com.xiaomi.wearable, alt com.xiaomi.fit)
 * 2. Sweatcoin (in.sweatco.app)
 *
 * Generic third-party application picking is removed.
 */
object HealthAppRegistry {

    private const val TAG = "HealthAppRegistry"

    data class HealthCategory(
        val key: String,
        val label: String,
        val searchKeywords: List<String>,
        val requiredPageMarkers: List<String> = emptyList()
    )

    data class PageLoadVerificationResult(
        val isLoaded: Boolean,
        val isLoading: Boolean,
        val isErrorScreen: Boolean,
        val isSelfScreen: Boolean,
        val matchedMarker: String? = null,
        val reason: String
    )

    enum class SupportedHealthApp(
        val primaryPackage: String,
        val altPackages: List<String>,
        val displayName: String,
        val workflowVersion: String,
        val categories: List<HealthCategory>
    ) {
        MI_FITNESS(
            primaryPackage = "com.xiaomi.wearable",
            altPackages = listOf("com.xiaomi.fit"),
            displayName = "Mi Fitness",
            workflowVersion = "MIFITNESS_WORKFLOW_V1",
            categories = listOf(
                HealthCategory("DAILY_OVERVIEW", "Daily overview", listOf("health", "status", "overview", "today", "goals", "summary"), listOf("health", "steps", "calories", "kcal", "sleep", "heart")),
                HealthCategory("SLEEP_SUMMARY", "Sleep summary", listOf("sleep", "deep sleep", "rem", "bedtime", "sleep score"), listOf("fell asleep", "wake-ups", "sleep efficiency", "deep sleep", "sleep score", "breathing score")),
                HealthCategory("STEPS", "Steps", listOf("step", "steps", "walk", "walking", "step count"), listOf("step", "steps", "distance", "daily summary", "walk")),
                HealthCategory("ACTIVE_CALORIES", "Active calories", listOf("active calories", "calories", "cal", "active", "kcal", "energy"), listOf("active calories", "calories", "kcal", "active", "energy")),
                HealthCategory("TOTAL_CALORIES", "Total calories", listOf("total calories", "resting calories", "total cal", "metabolic", "all calories", "calories"), listOf("total calories", "total", "about calories", "calories", "kcal", "resting")),
                HealthCategory("HEART_RATE", "Heart-rate summary", listOf("heart rate", "heart", "pulse", "resting", "bpm"), listOf("heart rate", "bpm", "pulse", "heart")),
                HealthCategory("RESTING_HEART_RATE", "Resting heart rate", listOf("resting heart rate", "resting hr", "rhr", "resting", "baseline"), listOf("resting heart rate", "resting", "rhr", "bpm", "heart rate")),
                HealthCategory("EXERCISE_HISTORY", "Exercise and workout history", listOf("workout", "exercise", "training", "history", "records", "workouts"), listOf("workout", "exercise", "history", "records", "training"))
            )
        ),
        SWEATCOIN(
            primaryPackage = "in.sweatco.app",
            altPackages = emptyList(),
            displayName = "Sweatcoin",
            workflowVersion = "SWEATCOIN_WORKFLOW_V1",
            categories = listOf(
                HealthCategory("DAILY_OVERVIEW", "Daily movement overview", listOf("today", "my stats", "steps", "daily", "boost", "home", "goal achieved", "sweatcoin"), listOf("today", "my stats", "steps", "daily", "sweatcoin", "goal achieved", "home")),
                HealthCategory("VERIFIED_STEPS", "Daily verified steps", listOf("verified", "send to wallet", "steps today", "convert", "steps"), listOf("verified", "steps", "converted", "send to wallet", "goal", "my stats")),
                HealthCategory("DAILY_EARNINGS", "Daily Sweatcoins earned", listOf("sweatcoin", "earned", "daily bonus", "reward", "balance"), listOf("balance", "sweatcoin", "swc", "earned", "daily bonus", "wallet")),
                HealthCategory("ACTIVITY_HISTORY", "Activity history", listOf("history", "transactions", "wallet", "activity", "see all", "view all transactions"), listOf("transactions", "activity", "history", "wallet", "see all", "swc"))
            )
        );

        fun allPackages(): List<String> = listOf(primaryPackage) + altPackages

        fun matchesPackage(pkg: String): Boolean {
            val p = pkg.trim().lowercase()
            return primaryPackage.lowercase() == p || altPackages.any { it.lowercase() == p }
        }
    }

    fun isSupported(packageName: String): Boolean {
        return SupportedHealthApp.values().any { it.matchesPackage(packageName) }
    }

    fun fromPackage(packageName: String): SupportedHealthApp? {
        return SupportedHealthApp.values().firstOrNull { it.matchesPackage(packageName) }
    }

    fun allSupportedPackages(): Set<String> {
        return SupportedHealthApp.values().flatMap { it.allPackages() }.toSet()
    }

    fun isAppInstalled(context: Context, app: SupportedHealthApp): Boolean {
        val pm = context.packageManager
        for (pkg in app.allPackages()) {
            try {
                pm.getPackageInfo(pkg, 0)
                return true
            } catch (_: PackageManager.NameNotFoundException) {}
        }
        return false
    }

    fun getInstalledPackageName(context: Context, app: SupportedHealthApp): String? {
        val pm = context.packageManager
        for (pkg in app.allPackages()) {
            try {
                pm.getPackageInfo(pkg, 0)
                return pkg
            } catch (_: PackageManager.NameNotFoundException) {}
        }
        return null
    }

    fun getInstalledVersion(context: Context, app: SupportedHealthApp): String? {
        val pm = context.packageManager
        for (pkg in app.allPackages()) {
            try {
                val info = pm.getPackageInfo(pkg, 0)
                return info.versionName
            } catch (_: PackageManager.NameNotFoundException) {}
        }
        return null
    }

    fun launchApp(context: Context, app: SupportedHealthApp): Boolean {
        val pm = context.packageManager
        for (pkg in app.allPackages()) {
            val intent = pm.getLaunchIntentForPackage(pkg)
            if (intent != null) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                Log.i(TAG, "Launched supported health app: ${app.displayName} ($pkg)")
                return true
            }
        }
        Log.w(TAG, "Could not launch ${app.displayName}: package not found")
        return false
    }

    fun detectForegroundApp(context: Context): SupportedHealthApp? {
        // Method 1: Ask active StrictAccessibilityService
        try {
            val service = StrictAccessibilityService.activeInstance
            if (service != null) {
                val fg = service.detectCurrentForegroundPackage()
                if (!fg.isNullOrBlank()) {
                    val app = fromPackage(fg)
                    if (app != null) return app
                }
            }
        } catch (_: Exception) {}

        // Method 2: Check UsageStatsManager
        try {
            val fg = FloatingHealthAssistantController.getForegroundAppPackage(context)
            if (fg.isNotBlank()) {
                val app = fromPackage(fg)
                if (app != null) return app
            }
        } catch (_: Exception) {}

        return null
    }

    fun getAppMetadata(context: Context, app: SupportedHealthApp): JSONObject {
        val installedPkg = getInstalledPackageName(context, app)
        val version = getInstalledVersion(context, app) ?: "NOT_INSTALLED"
        val isInstalled = installedPkg != null

        return JSONObject().apply {
            put("package_name", installedPkg ?: app.primaryPackage)
            put("application_display_name", app.displayName)
            put("installed_version", version)
            put("capture_workflow_version", app.workflowVersion)
            put("is_installed", isInstalled)
            put("automation_compatibility", if (isInstalled) "COMPATIBLE" else "NOT_INSTALLED")
            put("supported_dashboard_categories", JSONArray().apply {
                app.categories.forEach { put(it.key) }
            })
        }
    }

    /**
     * Verifies via accessibility node texts (and optional content stability) that the target
     * screen actually loaded rather than showing an empty view, spinner, crash, or StrictRecords UI.
     */
    fun verifyPageLoaded(
        app: SupportedHealthApp,
        categoryKey: String,
        visibleTexts: List<String>,
        previousTexts: List<String> = emptyList(),
        requireStability: Boolean = false
    ): PageLoadVerificationResult {
        val cleaned = visibleTexts.map { it.trim() }.filter { it.isNotEmpty() }
        if (cleaned.isEmpty()) {
            return PageLoadVerificationResult(
                isLoaded = false,
                isLoading = false,
                isErrorScreen = false,
                isSelfScreen = false,
                reason = "Accessibility node hierarchy is empty; page has not rendered."
            )
        }

        val joinedLower = cleaned.joinToString("\n").lowercase(java.util.Locale.ROOT)
        val selfMarkers = listOf("daily health evidence", "diet & health", "capture checklist (", "strictrecords")
        if (selfMarkers.count { joinedLower.contains(it) } >= 2) {
            return PageLoadVerificationResult(
                isLoaded = false,
                isLoading = false,
                isErrorScreen = false,
                isSelfScreen = true,
                reason = "StrictRecords UI is still in foreground instead of ${app.displayName}."
            )
        }

        val errorMarkers = listOf("exceptionview", "runtimeerror", "something went wrong", "has stopped")
        if (errorMarkers.any { joinedLower.contains(it) }) {
            return PageLoadVerificationResult(
                isLoaded = false,
                isLoading = false,
                isErrorScreen = true,
                isSelfScreen = false,
                reason = "Target app displayed an internal error view."
            )
        }

        val loadingMarkers = listOf("minting coins", "loading...", "please wait", "syncing")
        val isLoading = cleaned.any { txt ->
            val low = txt.lowercase(java.util.Locale.ROOT)
            loadingMarkers.any { m -> low == m || low.contains("minting coins") || low.contains("please wait") }
        }
        if (isLoading) {
            return PageLoadVerificationResult(
                isLoaded = false,
                isLoading = true,
                isErrorScreen = false,
                isSelfScreen = false,
                reason = "Target screen is still loading/minting."
            )
        }

        val cat = app.categories.firstOrNull { it.key.equals(categoryKey, ignoreCase = true) }
        if (app == SupportedHealthApp.MI_FITNESS && categoryKey.equals("SLEEP_SUMMARY", ignoreCase = true)) {
            // The Health landing card already contains the word “Sleep” and the
            // duration. Require multiple report-only details so it cannot be
            // mistaken for the actual sleep report behind the loading transition.
            val sleepDetailMarkers = listOf(
                "fell asleep", "wake-ups", "sleep efficiency", "deep sleep",
                "light sleep", "rem", "breathing score", "sleep score"
            )
            val matchedCount = sleepDetailMarkers.count { marker -> joinedLower.contains(marker) }
            if (matchedCount < 2) {
                return PageLoadVerificationResult(
                    isLoaded = false,
                    isLoading = true,
                    isErrorScreen = false,
                    isSelfScreen = false,
                    reason = "Mi Fitness sleep report is still loading or the Health overview is still visible (${matchedCount}/2 detail markers)."
                )
            }
        }
        val markers = (cat?.requiredPageMarkers?.takeIf { it.isNotEmpty() } ?: cat?.searchKeywords).orEmpty()
        val matchedMarker = markers.firstOrNull { marker ->
            val m = marker.lowercase(java.util.Locale.ROOT)
            cleaned.any { it.lowercase(java.util.Locale.ROOT).contains(m) }
        }

        if (markers.isNotEmpty() && matchedMarker == null) {
            return PageLoadVerificationResult(
                isLoaded = false,
                isLoading = false,
                isErrorScreen = false,
                isSelfScreen = false,
                reason = "Expected page markers for $categoryKey not yet visible on screen."
            )
        }

        if (requireStability && previousTexts.isNotEmpty()) {
            val prevCleaned = previousTexts.map { it.trim() }.filter { it.isNotEmpty() }
            if (prevCleaned != cleaned) {
                return PageLoadVerificationResult(
                    isLoaded = false,
                    isLoading = false,
                    isErrorScreen = false,
                    isSelfScreen = false,
                    matchedMarker = matchedMarker,
                    reason = "Screen content still changing; waiting for layout stability."
                )
            }
        }

        return PageLoadVerificationResult(
            isLoaded = true,
            isLoading = false,
            isErrorScreen = false,
            isSelfScreen = false,
            matchedMarker = matchedMarker,
            reason = "Page verified loaded (marker=${matchedMarker ?: "non-empty"})."
        )
    }
}
