package com.strictrecords.app

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Operational state of StrictRecords' own [StrictAccessibilityService].
 */
enum class AccessibilityServiceOperationalState {
    ENABLED,
    DISABLED,
    ENABLED_BUT_NOT_OPERATIONAL,
    UNKNOWN
}

/**
 * Origin event that triggered the Accessibility Permission Reminder.
 */
enum class ReminderTriggerReason {
    NONE,
    FIRST_ADMIN_LOGIN,
    POINTS_RESET_ZERO,
    SETTINGS_RETURN
}

/**
 * Snapshot of low-level Accessibility detection signals from Settings, AccessibilityManager,
 * and the active [StrictAccessibilityService] binder instance.
 */
data class AccessibilityDetectionSnapshot(
    val state: AccessibilityServiceOperationalState,
    val accessibilityEnabledSetting: Int?,
    val matchesInSettingsSecure: Boolean,
    val matchesInAccessibilityManager: Boolean,
    val serviceOperational: Boolean,
    val targetComponentFlattened: String,
    val errorMessage: String? = null
)

/**
 * UI-ready reminder decision returned by [AccessibilityPermissionReminderController].
 */
data class AccessibilityReminderDecision(
    val shouldShowFlashCard: Boolean,
    val pendingReminder: Boolean,
    val state: AccessibilityServiceOperationalState,
    val triggerReason: ReminderTriggerReason,
    val countdownSecondsRemaining: Int,
    val countdownPaused: Boolean,
    val collapsedAfterExpiry: Boolean,
    val returnedStillDisabled: Boolean,
    val detectionSnapshot: AccessibilityDetectionSnapshot
)

/**
 * Abstraction for persisting reminder state per admin account and device.
 */
interface AccessibilityReminderStateStore {
    fun getBoolean(key: String, defaultValue: Boolean): Boolean
    fun putBoolean(key: String, value: Boolean)
    fun getString(key: String, defaultValue: String): String
    fun putString(key: String, value: String)
    fun getInt(key: String, defaultValue: Int): Int
    fun putInt(key: String, value: Int)
    fun getLong(key: String, defaultValue: Long): Long
    fun putLong(key: String, value: Long)
}

class SharedPreferencesAccessibilityReminderStore(
    private val prefs: SharedPreferences
) : AccessibilityReminderStateStore {
    override fun getBoolean(key: String, defaultValue: Boolean): Boolean = prefs.getBoolean(key, defaultValue)
    override fun putBoolean(key: String, value: Boolean) { prefs.edit().putBoolean(key, value).apply() }
    override fun getString(key: String, defaultValue: String): String = prefs.getString(key, defaultValue) ?: defaultValue
    override fun putString(key: String, value: String) { prefs.edit().putString(key, value).apply() }
    override fun getInt(key: String, defaultValue: Int): Int = prefs.getInt(key, defaultValue)
    override fun putInt(key: String, value: Int) { prefs.edit().putInt(key, value).apply() }
    override fun getLong(key: String, defaultValue: Long): Long = prefs.getLong(key, defaultValue)
    override fun putLong(key: String, value: Long) { prefs.edit().putLong(key, value).apply() }
}

/**
 * Pure detection & component-matching rules for [StrictAccessibilityService].
 */
object StrictAccessibilityServiceDetector {

    /**
     * Exact component matching against StrictRecords' own package and service class.
     * Never matches another application's accessibility service.
     */
    fun matchesComponent(
        rawEntry: String?,
        targetPackage: String,
        targetClassName: String
    ): Boolean {
        val cleaned = rawEntry?.trim().orEmpty()
        if (cleaned.isEmpty() || targetPackage.isBlank() || targetClassName.isBlank()) return false
        val slashIdx = cleaned.indexOf('/')
        if (slashIdx <= 0 || slashIdx >= cleaned.length - 1) return false
        val entryPkg = cleaned.substring(0, slashIdx).trim()
        val entryClsRaw = cleaned.substring(slashIdx + 1).trim()
        if (!entryPkg.equals(targetPackage.trim(), ignoreCase = false)) return false
        val normalizedCls = if (entryClsRaw.startsWith(".")) {
            entryPkg + entryClsRaw
        } else {
            entryClsRaw
        }
        val expectedNormalized = if (targetClassName.startsWith(".")) {
            targetPackage.trim() + targetClassName.trim()
        } else {
            targetClassName.trim()
        }
        return normalizedCls == expectedNormalized
    }

    fun containsTargetComponent(
        enabledServicesColonList: String?,
        targetPackage: String,
        targetClassName: String
    ): Boolean {
        val raw = enabledServicesColonList.orEmpty()
        if (raw.isBlank()) return false
        return raw.split(':').any { token ->
            matchesComponent(token, targetPackage, targetClassName)
        }
    }

    fun classifyState(
        settingsReadOk: Boolean,
        accessibilityEnabledSetting: Int?,
        matchesInSettingsSecure: Boolean,
        managerReadOk: Boolean,
        matchesInAccessibilityManager: Boolean,
        serviceOperational: Boolean,
        targetComponentFlattened: String,
        errorMessage: String? = null
    ): AccessibilityDetectionSnapshot {
        val state = when {
            serviceOperational -> AccessibilityServiceOperationalState.ENABLED
            !settingsReadOk && !managerReadOk -> AccessibilityServiceOperationalState.UNKNOWN
            !settingsReadOk -> {
                if (managerReadOk && matchesInAccessibilityManager) {
                    AccessibilityServiceOperationalState.ENABLED_BUT_NOT_OPERATIONAL
                } else {
                    AccessibilityServiceOperationalState.UNKNOWN
                }
            }
            (accessibilityEnabledSetting == 1 && matchesInSettingsSecure) ||
                (accessibilityEnabledSetting != 0 && matchesInAccessibilityManager) -> {
                AccessibilityServiceOperationalState.ENABLED_BUT_NOT_OPERATIONAL
            }
            else -> AccessibilityServiceOperationalState.DISABLED
        }
        return AccessibilityDetectionSnapshot(
            state = state,
            accessibilityEnabledSetting = accessibilityEnabledSetting,
            matchesInSettingsSecure = matchesInSettingsSecure,
            matchesInAccessibilityManager = matchesInAccessibilityManager,
            serviceOperational = serviceOperational,
            targetComponentFlattened = targetComponentFlattened,
            errorMessage = errorMessage
        )
    }

    fun inspectSystem(context: Context): AccessibilityDetectionSnapshot {
        val appCtx = context.applicationContext ?: context
        val targetComponent = ComponentName(appCtx, StrictAccessibilityService::class.java)
        val targetFlattened = targetComponent.flattenToString()

        var settingsReadOk = false
        var accessibilityEnabled: Int? = null
        var matchesInSettings = false
        var settingsErr: String? = null

        try {
            accessibilityEnabled = try {
                Settings.Secure.getInt(
                    appCtx.contentResolver,
                    Settings.Secure.ACCESSIBILITY_ENABLED
                )
            } catch (_: Settings.SettingNotFoundException) {
                0
            }
            val enabledServicesStr = Settings.Secure.getString(
                appCtx.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            )
            matchesInSettings = containsTargetComponent(
                enabledServicesStr,
                targetComponent.packageName,
                targetComponent.className
            )
            settingsReadOk = true
        } catch (t: Throwable) {
            settingsErr = t.javaClass.simpleName
        }

        var managerReadOk = false
        var matchesInManager = false
        var managerErr: String? = null

        try {
            val am = appCtx.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
            if (am != null) {
                val enabledList = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                matchesInManager = enabledList.any { info ->
                    val si = info?.resolveInfo?.serviceInfo
                    if (si != null) {
                        si.packageName == targetComponent.packageName &&
                            matchesComponent("${si.packageName}/${si.name}", targetComponent.packageName, targetComponent.className)
                    } else {
                        matchesComponent(info?.id, targetComponent.packageName, targetComponent.className)
                    }
                }
                managerReadOk = true
            } else {
                managerErr = "AccessibilityManagerNull"
            }
        } catch (t: Throwable) {
            managerErr = t.javaClass.simpleName
        }

        val operational = StrictAccessibilityService.isBoundAndOperational()
        val err = listOfNotNull(settingsErr, managerErr).joinToString("; ").ifBlank { null }

        return classifyState(
            settingsReadOk = settingsReadOk,
            accessibilityEnabledSetting = accessibilityEnabled,
            matchesInSettingsSecure = matchesInSettings,
            managerReadOk = managerReadOk,
            matchesInAccessibilityManager = matchesInManager,
            serviceOperational = operational,
            targetComponentFlattened = targetFlattened,
            errorMessage = err
        )
    }
}

/**
 * Pure state-machine controller governing when the Accessibility Permission Flash Card
 * displays, counts down (30s), pauses on Settings redirect, collapses on expiry, or clears
 * upon confirmed Accessibility activation.
 */
class AccessibilityPermissionReminderController(
    private val store: AccessibilityReminderStateStore
) {
    companion object {
        const val DEFAULT_COUNTDOWN_SECONDS = 30
        private const val KEY_PENDING_REMINDER = "pending_reminder"
        private const val KEY_PENDING_REASON = "pending_reason"
        private const val KEY_PENDING_RESET_TX = "pending_reset_tx"
        private const val KEY_LAST_HANDLED_RESET_TX = "last_handled_reset_tx"
        private const val KEY_FLASH_DISMISSED_LATER = "flash_dismissed_later"
        private const val KEY_FLASH_COLLAPSED_EXPIRED = "flash_collapsed_expired"
        private const val KEY_COUNTDOWN_PAUSED = "countdown_paused"
        private const val KEY_COUNTDOWN_SECONDS = "countdown_seconds"
        private const val KEY_COUNTDOWN_DEADLINE_WALL_MS = "countdown_deadline_wall_ms"
        private const val KEY_COUNTDOWN_PAUSED_REM_MS = "countdown_paused_remaining_ms"
        private const val KEY_LAST_TICK_WALL_MS = "countdown_last_tick_wall_ms"
        private const val KEY_RECOVERY_RECORDED_MS = "last_recovery_recorded_ms"
        private const val KEY_OPENED_SETTINGS = "opened_settings_from_flash"
        private const val KEY_RETURNED_STILL_DISABLED = "returned_still_disabled"
        private const val KEY_LAST_CHECKED_MS = "last_checked_ms"

        fun firstLoginKey(adminAccountId: String, deviceId: String): String {
            val safeAcct = adminAccountId.trim().ifBlank { "default_admin" }
                .replace(Regex("[^A-Za-z0-9._-]"), "_")
            val safeDev = deviceId.trim().ifBlank { "unknown_device" }
                .replace(Regex("[^A-Za-z0-9._-]"), "_")
            return "first_admin_login_completed_${safeAcct}_${safeDev}"
        }
    }

    fun isFirstAdminLoginCompleted(adminAccountId: String, deviceId: String): Boolean {
        return store.getBoolean(firstLoginKey(adminAccountId, deviceId), false)
    }

    private fun isServiceHealthy(snapshot: AccessibilityDetectionSnapshot): Boolean {
        return snapshot.state == AccessibilityServiceOperationalState.ENABLED
    }

    private fun clearPendingState(recoveredAtMs: Long = 0L) {
        val wasPending = store.getBoolean(KEY_PENDING_REMINDER, false)
        if (wasPending && recoveredAtMs > 0L) {
            store.putLong(KEY_RECOVERY_RECORDED_MS, recoveredAtMs)
        }
        store.putBoolean(KEY_PENDING_REMINDER, false)
        store.putString(KEY_PENDING_REASON, ReminderTriggerReason.NONE.name)
        store.putBoolean(KEY_FLASH_DISMISSED_LATER, false)
        store.putBoolean(KEY_FLASH_COLLAPSED_EXPIRED, false)
        store.putBoolean(KEY_COUNTDOWN_PAUSED, false)
        store.putInt(KEY_COUNTDOWN_SECONDS, DEFAULT_COUNTDOWN_SECONDS)
        store.putLong(KEY_COUNTDOWN_DEADLINE_WALL_MS, 0L)
        store.putLong(KEY_COUNTDOWN_PAUSED_REM_MS, 0L)
        store.putLong(KEY_LAST_TICK_WALL_MS, 0L)
        store.putBoolean(KEY_OPENED_SETTINGS, false)
        store.putBoolean(KEY_RETURNED_STILL_DISABLED, false)
    }

    private fun activateReminder(
        reason: ReminderTriggerReason,
        resetTxId: String = "",
        nowMs: Long = System.currentTimeMillis()
    ) {
        store.putBoolean(KEY_PENDING_REMINDER, true)
        store.putString(KEY_PENDING_REASON, reason.name)
        if (resetTxId.isNotBlank()) {
            store.putString(KEY_PENDING_RESET_TX, resetTxId)
        }
        store.putBoolean(KEY_FLASH_DISMISSED_LATER, false)
        store.putBoolean(KEY_FLASH_COLLAPSED_EXPIRED, false)
        store.putBoolean(KEY_COUNTDOWN_PAUSED, false)
        store.putInt(KEY_COUNTDOWN_SECONDS, DEFAULT_COUNTDOWN_SECONDS)
        store.putLong(KEY_COUNTDOWN_DEADLINE_WALL_MS, nowMs + DEFAULT_COUNTDOWN_SECONDS * 1000L)
        store.putLong(KEY_COUNTDOWN_PAUSED_REM_MS, 0L)
        store.putLong(KEY_LAST_TICK_WALL_MS, nowMs)
        store.putBoolean(KEY_OPENED_SETTINGS, false)
        store.putBoolean(KEY_RETURNED_STILL_DISABLED, false)
    }

    fun currentDecision(snapshot: AccessibilityDetectionSnapshot, nowMs: Long = System.currentTimeMillis()): AccessibilityReminderDecision {
        store.putLong(KEY_LAST_CHECKED_MS, nowMs)
        if (isServiceHealthy(snapshot)) {
            clearPendingState(recoveredAtMs = nowMs)
            return AccessibilityReminderDecision(
                shouldShowFlashCard = false,
                pendingReminder = false,
                state = snapshot.state,
                triggerReason = ReminderTriggerReason.NONE,
                countdownSecondsRemaining = 0,
                countdownPaused = false,
                collapsedAfterExpiry = false,
                returnedStillDisabled = false,
                detectionSnapshot = snapshot
            )
        }

        val pending = store.getBoolean(KEY_PENDING_REMINDER, false)
        val dismissedLater = store.getBoolean(KEY_FLASH_DISMISSED_LATER, false)
        var collapsedExpired = store.getBoolean(KEY_FLASH_COLLAPSED_EXPIRED, false)
        val reasonStr = store.getString(KEY_PENDING_REASON, ReminderTriggerReason.NONE.name)
        val reason = runCatching { ReminderTriggerReason.valueOf(reasonStr) }.getOrDefault(ReminderTriggerReason.NONE)
        val paused = store.getBoolean(KEY_COUNTDOWN_PAUSED, false)
        val returnedStillDisabled = store.getBoolean(KEY_RETURNED_STILL_DISABLED, false)

        val deadlineMs = store.getLong(KEY_COUNTDOWN_DEADLINE_WALL_MS, 0L)
        val pausedRemMs = store.getLong(KEY_COUNTDOWN_PAUSED_REM_MS, 0L)
        val storedSeconds = store.getInt(KEY_COUNTDOWN_SECONDS, DEFAULT_COUNTDOWN_SECONDS).coerceIn(0, DEFAULT_COUNTDOWN_SECONDS)

        val seconds = if (!pending) {
            storedSeconds
        } else if (paused && pausedRemMs > 0L) {
            ((pausedRemMs + 999L) / 1000L).toInt().coerceIn(0, DEFAULT_COUNTDOWN_SECONDS)
        } else if (deadlineMs > 0L && nowMs > store.getLong(KEY_LAST_TICK_WALL_MS, nowMs) + 1200L) {
            // Recompute remaining countdown directly from persisted deadline across app background, kill & reboot!
            val remSec = ((deadlineMs - nowMs + 999L) / 1000L).toInt().coerceIn(0, DEFAULT_COUNTDOWN_SECONDS)
            store.putInt(KEY_COUNTDOWN_SECONDS, remSec)
            if (remSec <= 0 && !collapsedExpired) {
                collapsedExpired = true
                store.putBoolean(KEY_FLASH_COLLAPSED_EXPIRED, true)
            }
            remSec
        } else {
            storedSeconds
        }

        val shouldShowFlash = pending && !dismissedLater && !collapsedExpired && seconds > 0

        return AccessibilityReminderDecision(
            shouldShowFlashCard = shouldShowFlash,
            pendingReminder = pending,
            state = snapshot.state,
            triggerReason = reason,
            countdownSecondsRemaining = seconds,
            countdownPaused = paused,
            collapsedAfterExpiry = collapsedExpired,
            returnedStillDisabled = returnedStillDisabled,
            detectionSnapshot = snapshot
        )
    }

    /**
     * Evaluates Accessibility reminder upon successful Administrator PIN authentication.
     * Ordinary app launch must NOT call this method.
     */
    fun onFirstAdminLoginSuccess(
        adminAccountId: String,
        deviceId: String,
        snapshot: AccessibilityDetectionSnapshot,
        nowMs: Long = System.currentTimeMillis()
    ): AccessibilityReminderDecision {
        val loginKey = firstLoginKey(adminAccountId, deviceId)
        val alreadyCompleted = store.getBoolean(loginKey, false)
        if (isServiceHealthy(snapshot)) {
            store.putBoolean(loginKey, true)
            return currentDecision(snapshot, nowMs)
        }
        if (!alreadyCompleted) {
            store.putBoolean(loginKey, true)
            activateReminder(ReminderTriggerReason.FIRST_ADMIN_LOGIN, nowMs = nowMs)
        }
        return currentDecision(snapshot, nowMs)
    }

    /**
     * Evaluates Accessibility reminder after a confirmed zero-points reset.
     * Prevents duplicate triggers for the same [resetTxId] and never triggers before confirmation.
     */
    fun onPointsResetConfirmed(
        resetTxId: String,
        balanceRefreshedToZero: Boolean,
        snapshot: AccessibilityDetectionSnapshot,
        nowMs: Long = System.currentTimeMillis()
    ): AccessibilityReminderDecision {
        if (!balanceRefreshedToZero) {
            return currentDecision(snapshot, nowMs)
        }
        val cleanTxId = resetTxId.trim()
        val lastHandled = store.getString(KEY_LAST_HANDLED_RESET_TX, "")
        if (cleanTxId.isNotEmpty() && cleanTxId == lastHandled) {
            return currentDecision(snapshot, nowMs)
        }
        if (cleanTxId.isNotEmpty()) {
            store.putString(KEY_LAST_HANDLED_RESET_TX, cleanTxId)
        }
        if (isServiceHealthy(snapshot)) {
            clearPendingState(recoveredAtMs = nowMs)
            return currentDecision(snapshot, nowMs)
        }
        activateReminder(ReminderTriggerReason.POINTS_RESET_ZERO, resetTxId = cleanTxId, nowMs = nowMs)
        return currentDecision(snapshot, nowMs)
    }

    /**
     * Rechecks Accessibility Service state when the app resumes (including Settings return
     * and app restart). Never assumes Settings visit granted the permission.
     */
    fun onForegroundResumed(
        snapshot: AccessibilityDetectionSnapshot,
        nowMs: Long = System.currentTimeMillis()
    ): AccessibilityReminderDecision {
        if (isServiceHealthy(snapshot)) {
            clearPendingState(recoveredAtMs = nowMs)
            return currentDecision(snapshot, nowMs)
        }
        val openedSettings = store.getBoolean(KEY_OPENED_SETTINGS, false)
        if (openedSettings) {
            store.putBoolean(KEY_OPENED_SETTINGS, false)
            store.putBoolean(KEY_COUNTDOWN_PAUSED, false)
            store.putBoolean(KEY_RETURNED_STILL_DISABLED, true)
            val pausedRem = store.getLong(KEY_COUNTDOWN_PAUSED_REM_MS, 0L)
            if (pausedRem > 0L) {
                store.putLong(KEY_COUNTDOWN_DEADLINE_WALL_MS, nowMs + pausedRem)
                store.putLong(KEY_COUNTDOWN_PAUSED_REM_MS, 0L)
                store.putLong(KEY_LAST_TICK_WALL_MS, nowMs)
            }
        }
        return currentDecision(snapshot, nowMs)
    }

    /**
     * Pauses the countdown when the user selects "Enable Accessibility".
     */
    fun onEnableAccessibilityClicked(
        snapshot: AccessibilityDetectionSnapshot,
        nowMs: Long = System.currentTimeMillis()
    ): AccessibilityReminderDecision {
        val curDeadline = store.getLong(KEY_COUNTDOWN_DEADLINE_WALL_MS, 0L)
        val curSecs = store.getInt(KEY_COUNTDOWN_SECONDS, DEFAULT_COUNTDOWN_SECONDS)
        val remMs = if (curDeadline > nowMs) (curDeadline - nowMs) else (curSecs * 1000L)
        store.putBoolean(KEY_PENDING_REMINDER, true)
        store.putBoolean(KEY_COUNTDOWN_PAUSED, true)
        store.putLong(KEY_COUNTDOWN_PAUSED_REM_MS, remMs.coerceAtLeast(1000L))
        store.putBoolean(KEY_OPENED_SETTINGS, true)
        return currentDecision(snapshot, nowMs)
    }

    /**
     * Dismisses the flash card when "Remind Me Later" is chosen, retaining the active
     * countdown & persistent dashboard reminder until Accessibility is enabled.
     */
    fun onRemindLaterClicked(
        snapshot: AccessibilityDetectionSnapshot,
        nowMs: Long = System.currentTimeMillis()
    ): AccessibilityReminderDecision {
        store.putBoolean(KEY_PENDING_REMINDER, true)
        store.putBoolean(KEY_FLASH_DISMISSED_LATER, true)
        store.putBoolean(KEY_COUNTDOWN_PAUSED, false)
        if (store.getLong(KEY_COUNTDOWN_DEADLINE_WALL_MS, 0L) <= 0L) {
            val curSecs = store.getInt(KEY_COUNTDOWN_SECONDS, DEFAULT_COUNTDOWN_SECONDS).coerceAtLeast(1)
            store.putLong(KEY_COUNTDOWN_DEADLINE_WALL_MS, nowMs + curSecs * 1000L)
        }
        return currentDecision(snapshot, nowMs)
    }

    /**
     * Re-opens the flash card from the persistent dashboard status card action if desired.
     */
    fun onExpandFromDashboard(
        snapshot: AccessibilityDetectionSnapshot,
        nowMs: Long = System.currentTimeMillis()
    ): AccessibilityReminderDecision {
        if (isServiceHealthy(snapshot)) {
            clearPendingState(recoveredAtMs = nowMs)
            return currentDecision(snapshot, nowMs)
        }
        val existingReason = runCatching {
            ReminderTriggerReason.valueOf(store.getString(KEY_PENDING_REASON, ReminderTriggerReason.NONE.name))
        }.getOrDefault(ReminderTriggerReason.NONE)
        activateReminder(existingReason, nowMs = nowMs)
        return currentDecision(snapshot, nowMs)
    }

    /**
     * Advances the countdown timer by 1 second (keeps ticking even if dismissed later!);
     * collapses to persistent dashboard reminder at 0.
     */
    fun tickCountdownOneSecond(
        snapshot: AccessibilityDetectionSnapshot,
        nowMs: Long = System.currentTimeMillis()
    ): AccessibilityReminderDecision {
        if (isServiceHealthy(snapshot)) {
            clearPendingState(recoveredAtMs = nowMs)
            return currentDecision(snapshot, nowMs)
        }
        val paused = store.getBoolean(KEY_COUNTDOWN_PAUSED, false)
        val pending = store.getBoolean(KEY_PENDING_REMINDER, false)
        val collapsed = store.getBoolean(KEY_FLASH_COLLAPSED_EXPIRED, false)
        if (!pending || paused || collapsed) {
            return currentDecision(snapshot, nowMs)
        }
        val current = store.getInt(KEY_COUNTDOWN_SECONDS, DEFAULT_COUNTDOWN_SECONDS)
        val deadlineMs = store.getLong(KEY_COUNTDOWN_DEADLINE_WALL_MS, 0L)
        val lastTick = store.getLong(KEY_LAST_TICK_WALL_MS, nowMs)
        val next = if (deadlineMs > 0L && (nowMs - lastTick) >= 1200L) {
            ((deadlineMs - nowMs + 999L) / 1000L).toInt().coerceIn(0, DEFAULT_COUNTDOWN_SECONDS)
        } else {
            (current - 1).coerceAtLeast(0).also { decremented ->
                store.putLong(KEY_COUNTDOWN_DEADLINE_WALL_MS, nowMs + decremented * 1000L)
            }
        }
        store.putLong(KEY_LAST_TICK_WALL_MS, nowMs)
        store.putInt(KEY_COUNTDOWN_SECONDS, next)
        if (next <= 0) {
            store.putBoolean(KEY_FLASH_COLLAPSED_EXPIRED, true)
        }
        return currentDecision(snapshot, nowMs)
    }

    fun getLastRecoveredAtMs(): Long = store.getLong(KEY_RECOVERY_RECORDED_MS, 0L)

    fun getLastCheckedMs(): Long = store.getLong(KEY_LAST_CHECKED_MS, 0L)
}

/**
 * Android entrypoint singleton coordinating detection, persistence, lifecycle notifications,
 * and Android Accessibility Settings navigation.
 */
object AccessibilityPermissionReminderManager {

    private const val PREFS_NAME = "strict_accessibility_permission_reminder"

    fun interface StateChangeListener {
        fun onAccessibilityReminderUpdated(decision: AccessibilityReminderDecision)
    }

    private val listeners = CopyOnWriteArraySet<StateChangeListener>()

    @Volatile
    private var appPrefsController: AccessibilityPermissionReminderController? = null

    @Volatile
    private var customInspector: ((Context) -> AccessibilityDetectionSnapshot)? = null

    @Volatile
    private var customStoreForTesting: AccessibilityReminderStateStore? = null

    fun setInspectorForTesting(inspector: ((Context) -> AccessibilityDetectionSnapshot)?) {
        customInspector = inspector
    }

    fun setStoreForTesting(store: AccessibilityReminderStateStore?) {
        customStoreForTesting = store
        appPrefsController = store?.let { AccessibilityPermissionReminderController(it) }
    }

    fun resetForTesting() {
        customInspector = null
        customStoreForTesting = null
        appPrefsController = null
        listeners.clear()
    }

    private fun controller(context: Context): AccessibilityPermissionReminderController {
        val testStore = customStoreForTesting
        if (testStore != null) {
            return appPrefsController ?: AccessibilityPermissionReminderController(testStore).also {
                appPrefsController = it
            }
        }
        val existing = appPrefsController
        if (existing != null) return existing
        val appCtx = context.applicationContext ?: context
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return AccessibilityPermissionReminderController(SharedPreferencesAccessibilityReminderStore(prefs)).also {
            appPrefsController = it
        }
    }

    fun addListener(listener: StateChangeListener) {
        listeners.add(listener)
    }

    fun removeListener(listener: StateChangeListener) {
        listeners.remove(listener)
    }

    private fun notifyListeners(decision: AccessibilityReminderDecision) {
        for (l in listeners) {
            runCatching { l.onAccessibilityReminderUpdated(decision) }
        }
    }

    fun inspectCurrentState(context: Context): AccessibilityDetectionSnapshot {
        return customInspector?.invoke(context) ?: StrictAccessibilityServiceDetector.inspectSystem(context)
    }

    fun getCurrentDecision(context: Context): AccessibilityReminderDecision {
        val snapshot = inspectCurrentState(context)
        runCatching {
            AccessibilityOffCounter.recordObservedState(
                context,
                snapshot.state == AccessibilityServiceOperationalState.ENABLED
            )
        }
        return controller(context).currentDecision(snapshot)
    }

    fun onFirstAdminLoginSuccess(
        context: Context,
        adminAccountId: String,
        deviceId: String
    ): AccessibilityReminderDecision {
        val snapshot = inspectCurrentState(context)
        val decision = controller(context).onFirstAdminLoginSuccess(adminAccountId, deviceId, snapshot)
        notifyListeners(decision)
        return decision
    }

    fun onPointsResetConfirmed(
        context: Context,
        resetTxId: String,
        balanceRefreshedToZero: Boolean
    ): AccessibilityReminderDecision {
        val snapshot = inspectCurrentState(context)
        val decision = controller(context).onPointsResetConfirmed(resetTxId, balanceRefreshedToZero, snapshot)
        notifyListeners(decision)
        return decision
    }

    fun onForegroundResumed(context: Context): AccessibilityReminderDecision {
        val snapshot = inspectCurrentState(context)
        val decision = controller(context).onForegroundResumed(snapshot)
        notifyListeners(decision)
        return decision
    }

    fun onServiceLifecycleChanged(context: Context): AccessibilityReminderDecision {
        val snapshot = inspectCurrentState(context)
        val decision = controller(context).currentDecision(snapshot)
        notifyListeners(decision)
        return decision
    }

    fun tickCountdownOneSecond(context: Context): AccessibilityReminderDecision {
        val snapshot = inspectCurrentState(context)
        val decision = controller(context).tickCountdownOneSecond(snapshot)
        return decision
    }

    fun onRemindLaterClicked(context: Context): AccessibilityReminderDecision {
        val snapshot = inspectCurrentState(context)
        val decision = controller(context).onRemindLaterClicked(snapshot)
        notifyListeners(decision)
        return decision
    }

    fun onEnableAccessibilityClicked(context: Context): AccessibilityReminderDecision {
        val snapshot = inspectCurrentState(context)
        val decision = controller(context).onEnableAccessibilityClicked(snapshot)
        notifyListeners(decision)
        openAccessibilitySettings(context)
        return decision
    }

    fun openAccessibilitySettings(context: Context) {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
    }
}
