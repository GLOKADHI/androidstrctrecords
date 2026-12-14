@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import android.provider.Settings
import android.view.accessibility.AccessibilityNodeInfo
import java.util.Locale

/**
 * Strict Read-Only External App Automation Policy.
 *
 * Enforces strict read-only boundaries across Mi Fitness and Sweatcoin.
 * Guarantees that automated interactions NAVIGATE, VIEW, SCROLL, and CAPTURE,
 * but NEVER MODIFY, DELETE, CREATE, PURCHASE, CLAIM, SPEND, or ALTER data.
 */
object HealthNavigationPolicy {

    /**
     * Mandatory minimum wait budget (>= 15 seconds) on each external health app screen
     * before declaring data unavailable or navigation failed.
     */
    const val MIN_SCREEN_LOAD_WAIT_MS: Long = 15_000L

    data class AccessibilityGateResult(
        val canStartAutomation: Boolean,
        val accessibilityEnabledInSettings: Boolean,
        val accessibilityServiceConnected: Boolean,
        val mediaProjectionActive: Boolean,
        val blockingTitle: String,
        val blockingMessage: String,
        val actionableInstructions: List<String>
    )

    /**
     * Pure parser for Android Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES.
     */
    fun isServiceEnabledInSettingsValue(
        accessibilityEnabledFlag: Int,
        enabledServicesRaw: String?,
        packageName: String = "com.strictrecords.app",
        serviceClassName: String = "com.strictrecords.app.StrictAccessibilityService"
    ): Boolean {
        if (accessibilityEnabledFlag != 1) return false
        val raw = enabledServicesRaw?.trim().orEmpty()
        if (raw.isEmpty()) return false
        val simpleName = serviceClassName.substringAfterLast('.')
        val expectedFull = "$packageName/$serviceClassName".lowercase(Locale.ROOT)
        val expectedShort = "$packageName/.$simpleName".lowercase(Locale.ROOT)
        return raw.split(':').any { token ->
            val clean = token.trim().lowercase(Locale.ROOT)
            clean == expectedFull || clean == expectedShort
        }
    }

    /**
     * Explicitly verifies Android Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
     * (and ACCESSIBILITY_ENABLED) for StrictAccessibilityService.
     */
    fun isStrictAccessibilityEnabledInSettings(context: Context): Boolean {
        return try {
            val cr = context.contentResolver
            val enabledFlag = Settings.Secure.getInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 0)
            val enabledServices = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            isServiceEnabledInSettingsValue(
                accessibilityEnabledFlag = enabledFlag,
                enabledServicesRaw = enabledServices,
                packageName = context.packageName,
                serviceClassName = StrictAccessibilityService::class.java.name
            )
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Pre-flight gate before starting Mi Fitness or Sweatcoin automated navigation.
     * Never permits automation when Accessibility is disabled in Android Settings
     * or when MediaProjection screen capture consent is inactive.
     */
    fun evaluateNavigationGate(
        accessibilityEnabledInSettings: Boolean,
        accessibilityServiceConnected: Boolean,
        mediaProjectionActive: Boolean
    ): AccessibilityGateResult {
        if (!accessibilityEnabledInSettings) {
            return AccessibilityGateResult(
                canStartAutomation = false,
                accessibilityEnabledInSettings = false,
                accessibilityServiceConnected = accessibilityServiceConnected,
                mediaProjectionActive = mediaProjectionActive,
                blockingTitle = "Accessibility Service Required",
                blockingMessage = "StrictRecords Accessibility Service is disabled in Android Settings (ENABLED_ACCESSIBILITY_SERVICES). Automated navigation in Mi Fitness and Sweatcoin cannot verify pages or scroll without Accessibility enabled.",
                actionableInstructions = listOf(
                    "1. Tap 'Open Accessibility Settings' below.",
                    "2. Select 'Installed apps' or 'Downloaded services' -> 'StrictRecords'.",
                    "3. Turn ON the StrictRecords Accessibility Service toggle and confirm.",
                    "4. Return to StrictRecords and tap 'Start Capture' again."
                )
            )
        }
        if (!accessibilityServiceConnected) {
            return AccessibilityGateResult(
                canStartAutomation = false,
                accessibilityEnabledInSettings = true,
                accessibilityServiceConnected = false,
                mediaProjectionActive = mediaProjectionActive,
                blockingTitle = "Accessibility Service Reconnecting",
                blockingMessage = "StrictRecords Accessibility Service is enabled in Settings, but the Android binder is not connected yet. Wait a moment or toggle Accessibility off and back on.",
                actionableInstructions = listOf(
                    "1. Open Android Accessibility Settings if connection does not recover within 5 seconds.",
                    "2. Toggle StrictRecords Accessibility Service OFF then ON.",
                    "3. Return and retry automated capture."
                )
            )
        }
        if (!mediaProjectionActive) {
            return AccessibilityGateResult(
                canStartAutomation = false,
                accessibilityEnabledInSettings = true,
                accessibilityServiceConnected = true,
                mediaProjectionActive = false,
                blockingTitle = "Screen Capture Permission Required",
                blockingMessage = "MediaProjection screen capture consent is not active. Grant 'Entire screen' capture permission before collecting Mi Fitness or Sweatcoin screenshots.",
                actionableInstructions = listOf(
                    "1. Tap 'Grant Screen Capture' below.",
                    "2. Choose 'Entire screen' in the Android system dialog.",
                    "3. Automated capture will then verify each screen before saving."
                )
            )
        }
        return AccessibilityGateResult(
            canStartAutomation = true,
            accessibilityEnabledInSettings = true,
            accessibilityServiceConnected = true,
            mediaProjectionActive = true,
            blockingTitle = "Ready",
            blockingMessage = "Accessibility Service and MediaProjection capture are active.",
            actionableInstructions = emptyList()
        )
    }

    fun evaluateNavigationGate(
        context: Context,
        isServiceConnected: Boolean = StrictAccessibilityService.activeInstance != null,
        isMediaProjectionActive: Boolean = HealthScreenCaptureService.activeInstance != null
    ): AccessibilityGateResult {
        val enabledInSettings = isStrictAccessibilityEnabledInSettings(context)
        return evaluateNavigationGate(
            accessibilityEnabledInSettings = enabledInSettings,
            accessibilityServiceConnected = isServiceConnected,
            mediaProjectionActive = isMediaProjectionActive
        )
    }

    enum class RegisteredHealthApp(val defaultPackage: String, val knownPackages: List<String>, val namePatterns: List<String>) {
        MI_FITNESS("com.xiaomi.wearable", listOf("com.xiaomi.wearable", "com.xiaomi.fit", "com.mi.health"), listOf("wearable", "xiaomi")),
        SWEATCOIN("in.sweatco.app", listOf("in.sweatco.app"), listOf("sweatco"));

        companion object {
            fun fromPackage(pkg: String?): RegisteredHealthApp? {
                if (pkg.isNullOrBlank()) return null
                val p = pkg.lowercase(Locale.ROOT)
                return values().firstOrNull { app ->
                    app.knownPackages.any { p == it || p.startsWith(it) } ||
                    app.namePatterns.any { p.contains(it) }
                }
            }

            fun isRegistered(pkg: String?): Boolean = fromPackage(pkg) != null
        }
    }

    enum class ReadOnlyActionType {
        LAUNCH_REGISTERED_APP,
        OPEN_READ_ONLY_TAB,
        OPEN_READ_ONLY_DASHBOARD,
        OPEN_METRIC_DETAILS,
        SCROLL_UP,
        SCROLL_DOWN,
        SCROLL_LEFT,
        SCROLL_RIGHT,
        EXPAND_READ_ONLY_PANEL,
        NAVIGATE_BACK,
        CAPTURE_SCREEN,
        WAIT_FOR_LOADING,
        STOP_AUTOMATION
    }

    /**
     * Keywords strictly prohibited from being clicked, edited, or interacted with.
     */
    val PROHIBITED_KEYWORDS = listOf(
        "edit", "delete", "remove", "clear", "erase",
        "purchase", "buy", "pay", "order", "checkout", "cart",
        "claim", "redeem", "spend", "activate", "boost",
        "subscribe", "subscription",
        "settings", "setting", "preference", "preferences", "account settings",
        "profile", "permission", "permissions", "privacy settings",
        "unlink", "reset", "change goal", "set goal", "modify",
        "add workout", "add activity", "record workout", "log food", "create",
        "submit", "save changes", "confirm purchase", "try for $", "get started"
    )

    /**
     * Read-only navigation allowed terms / patterns (used to verify safe navigation).
     */
    val ALLOWED_NAVIGATION_TERMS = listOf(
        "health", "home", "sleep", "heart rate", "resting heart rate", "bpm",
        "blood pressure", "blood oxygen", "weight", "stress", "vitality", "vitality score",
        "steps", "calories", "active calories", "total calories", "moving", "exercise",
        "workout", "workouts", "workout history", "activity", "breaks", "standing",
        "balance", "transactions", "today", "yesterday", "day", "week", "month",
        "view all transactions", "details", "back", "navigate up"
    )

    data class ValidationResult(
        val isPermitted: Boolean,
        val reason: String
    )

    /**
     * Pre-action validation on action type, foreground package, and text/content description.
     */
    fun validateAction(
        actionType: ReadOnlyActionType,
        foregroundPackage: String?,
        targetText: String? = null,
        targetDescription: String? = null,
        className: String? = null
    ): ValidationResult {
        // 1. Package verification
        val app = RegisteredHealthApp.fromPackage(foregroundPackage)
        if (app == null) {
            return ValidationResult(
                isPermitted = false,
                reason = "BLOCKED: Foreground package '$foregroundPackage' is not among registered apps (Mi Fitness, Sweatcoin)."
            )
        }

        // 2. Action type verification
        // All ReadOnlyActionType enum constants are in the allowlist.

        // 3. Inspect target text and content description for prohibited keywords
        val textLower = (targetText ?: "").lowercase(Locale.ROOT).trim()
        val descLower = (targetDescription ?: "").lowercase(Locale.ROOT).trim()
        val combined = "$textLower $descLower"

        for (prohibited in PROHIBITED_KEYWORDS) {
            if (matchesKeyword(textLower, prohibited) || matchesKeyword(descLower, prohibited)) {
                return ValidationResult(
                    isPermitted = false,
                    reason = "BLOCKED: Target matches prohibited action keyword '$prohibited'."
                )
            }
        }

        // 4. Reject editable input fields (EditText / TextInput)
        val clazz = className ?: ""
        if (clazz.contains("EditText", ignoreCase = true) || clazz.contains("TextInput", ignoreCase = true)) {
            return ValidationResult(
                isPermitted = false,
                reason = "BLOCKED: Modifying text input fields is strictly prohibited."
            )
        }

        return ValidationResult(
            isPermitted = true,
            reason = "PERMITTED: Action $actionType on '${targetText ?: targetDescription ?: "element"}' conforms to Read-Only policy."
        )
    }

    /**
     * Inspects a live AccessibilityNodeInfo to enforce the read-only boundary before performing a click.
     */
    fun validateNodeAction(
        node: AccessibilityNodeInfo?,
        actionType: ReadOnlyActionType,
        foregroundPackage: String?
    ): ValidationResult {
        if (node == null) {
            return ValidationResult(false, "BLOCKED: Target accessibility node is null.")
        }

        val text = node.text?.toString()
        val desc = node.contentDescription?.toString()
        val clazz = node.className?.toString()

        // Check node itself
        val selfResult = validateAction(actionType, foregroundPackage, text, desc, clazz)
        if (!selfResult.isPermitted) return selfResult

        // Also inspect child nodes if present (e.g. nested buttons or text)
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val childText = child.text?.toString()
            val childDesc = child.contentDescription?.toString()
            val childClass = child.className?.toString()
            val childResult = validateAction(actionType, foregroundPackage, childText, childDesc, childClass)
            if (!childResult.isPermitted) {
                return childResult
            }
        }

        return ValidationResult(true, "PERMITTED: Node validated for read-only navigation.")
    }

    private fun matchesKeyword(source: String, keyword: String): Boolean {
        if (source.isEmpty()) return false
        val regex = "\\b${Regex.escape(keyword)}\\b".toRegex(RegexOption.IGNORE_CASE)
        return regex.containsMatchIn(source) || source.contains(keyword, ignoreCase = true)
    }
}
