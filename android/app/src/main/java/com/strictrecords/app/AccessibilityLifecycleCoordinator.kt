@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.util.Log

/**
 * Single authoritative lifecycle coordinator for StrictRecords' Accessibility permission
 * detection, persistent reminders, floating countdown overlays, and safe restoration cleanup.
 *
 * Designed as the single hook surface for [MainActivity], [StrictAccessibilityService],
 * and [StrictEnforcementService] so duplicate overlays or notifications never stack,
 * transient binder restarts never deduct points, and restoration immediately cancels
 * countdowns, alarms, notifications, and floating surfaces.
 */
object AccessibilityLifecycleCoordinator {

    private const val TAG = "A11yLifecycleCoord"
    const val ESCALATED_REMINDER_INTERVAL_MS = 30_000L

    data class EscalatedReminderState(
        val isEscalatedModeActive: Boolean,
        val isAccessibilityEnabled: Boolean,
        val disabledToday: Int,
        val lifetimeDisabled: Int,
        val isForeground: Boolean,
        val shouldShowReminderNow: Boolean,
        val nextReminderDueAtMs: Long,
        val canDismissPermanently: Boolean
    )

    data class PermissionHealthReport(
        val canDrawOverlays: Boolean,
        val canPostNotifications: Boolean,
        val isIgnoringBatteryOptimizations: Boolean,
        val overlayInstructions: List<String>,
        val notificationInstructions: List<String>,
        val batteryInstructions: List<String>
    )

    data class AccessibilityCoordinatorState(
        val detection: AccessibilityDetectionSnapshot,
        val graceStatus: AccessibilityGraceManager.AccessibilityStatus,
        val reminderDecision: AccessibilityReminderDecision,
        val permissions: PermissionHealthReport,
        val shouldShowFloatingCountdown: Boolean,
        val isRestored: Boolean
    )

    interface OverlayController {
        fun showCountdownOverlay(context: Context, remainingMs: Long)
        fun hideAllOverlays()
        fun dismissInAppFlashCard()
        fun onReturnedToForeground(context: Context)
    }

    interface EnvironmentAdapter {
        fun canDrawOverlays(context: Context): Boolean
        fun canPostNotifications(context: Context): Boolean
        fun isIgnoringBatteryOptimizations(context: Context): Boolean
    }

    private class DefaultOverlayController : OverlayController {
        override fun showCountdownOverlay(context: Context, remainingMs: Long) {
            if (!AccessibilityGraceManager.canDrawOverlay(context)) return
            FloatingAccessibilityFlashCardOverlay.hide()
            FloatingAccessibilityCountdownOverlay.showOrUpdate(context, remainingMs)
        }

        override fun hideAllOverlays() {
            runCatching { FloatingAccessibilityCountdownOverlay.hide() }
            runCatching { FloatingAccessibilityFlashCardOverlay.hide() }
            runCatching { AccessibilityWarningOverlay.hide() }
            runCatching { AccessibilityWarningOverlay.resetEntranceState() }
            runCatching { AccessibilityPermissionFlashCardUi.dismissFlashCardIfShowing() }
        }

        override fun dismissInAppFlashCard() {
            runCatching { AccessibilityPermissionFlashCardUi.dismissFlashCardIfShowing() }
        }

        override fun onReturnedToForeground(context: Context) {
            runCatching { FloatingAccessibilityFlashCardOverlay.hide() }
            runCatching { AccessibilityWarningOverlay.hide() }
            runCatching { FloatingAccessibilityCountdownOverlay.onAppReturnedToForeground(context) }
        }
    }

    private class DefaultEnvironmentAdapter : EnvironmentAdapter {
        override fun canDrawOverlays(context: Context): Boolean =
            AccessibilityGraceManager.canDrawOverlay(context)

        override fun canPostNotifications(context: Context): Boolean =
            AccessibilityGraceManager.canPostInterruptionNotifications(context)

        override fun isIgnoringBatteryOptimizations(context: Context): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true
            return runCatching {
                val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
                pm?.isIgnoringBatteryOptimizations(context.packageName) == true
            }.getOrDefault(false)
        }
    }

    private val mainHandler: Handler? by lazy {
        runCatching { Looper.getMainLooper()?.let { Handler(it) } }.getOrNull()
    }

    @Volatile
    private var customOverlayController: OverlayController? = null

    @Volatile
    private var customEnvironmentAdapter: EnvironmentAdapter? = null

    @Volatile
    private var isAppInForeground: Boolean = false

    @Volatile
    private var nextEscalatedReminderDueAtMs: Long = 0L

    @Volatile
    private var escalatedReminderRunnable: Runnable? = null

    @Volatile
    private var onEscalatedReminderDueCallback: ((EscalatedReminderState) -> Unit)? = null

    @Volatile
    private var onEscalatedRecoveryCallback: (() -> Unit)? = null

    fun setOverlayControllerForTesting(controller: OverlayController?) {
        customOverlayController = controller
    }

    fun setEnvironmentAdapterForTesting(adapter: EnvironmentAdapter?) {
        customEnvironmentAdapter = adapter
    }

    fun resetForTesting() {
        customOverlayController = null
        customEnvironmentAdapter = null
        cancelEscalatedReminderSchedule()
        isAppInForeground = false
        onEscalatedReminderDueCallback = null
        onEscalatedRecoveryCallback = null
    }

    @Synchronized
    private fun cancelEscalatedReminderSchedule() {
        escalatedReminderRunnable?.let { runnable ->
            mainHandler?.removeCallbacks(runnable)
        }
        escalatedReminderRunnable = null
        nextEscalatedReminderDueAtMs = 0L
    }

    /**
     * Evaluates the >10 daily disable escalated reminder state by rechecking the actual
     * Accessibility service status and updating [AccessibilityOffCounter].
     * Never applies points deductions or penalties.
     */
    fun getEscalatedReminderState(
        context: Context,
        nowMs: Long = System.currentTimeMillis()
    ): EscalatedReminderState {
        val appCtx = context.applicationContext ?: context
        val detection = AccessibilityPermissionReminderManager.inspectCurrentState(appCtx)
        val isEnabled = detection.state == AccessibilityServiceOperationalState.ENABLED
        val counter = AccessibilityOffCounter.recordObservedState(appCtx, isEnabled, nowMs)

        if (isEnabled) {
            cancelEscalatedReminderSchedule()
            return EscalatedReminderState(
                isEscalatedModeActive = false,
                isAccessibilityEnabled = true,
                disabledToday = counter.disabledToday,
                lifetimeDisabled = counter.lifetimeDisabled,
                isForeground = isAppInForeground,
                shouldShowReminderNow = false,
                nextReminderDueAtMs = 0L,
                canDismissPermanently = true
            )
        }

        val escalatedActive = counter.exceedsDailyThreshold
        if (!escalatedActive) {
            cancelEscalatedReminderSchedule()
            return EscalatedReminderState(
                isEscalatedModeActive = false,
                isAccessibilityEnabled = false,
                disabledToday = counter.disabledToday,
                lifetimeDisabled = counter.lifetimeDisabled,
                isForeground = isAppInForeground,
                shouldShowReminderNow = false,
                nextReminderDueAtMs = 0L,
                canDismissPermanently = false
            )
        }

        val dueAt = nextEscalatedReminderDueAtMs
        val shouldShowNow = isAppInForeground && (dueAt == 0L || nowMs >= dueAt)
        return EscalatedReminderState(
            isEscalatedModeActive = true,
            isAccessibilityEnabled = false,
            disabledToday = counter.disabledToday,
            lifetimeDisabled = counter.lifetimeDisabled,
            isForeground = isAppInForeground,
            shouldShowReminderNow = shouldShowNow,
            nextReminderDueAtMs = dueAt,
            canDismissPermanently = false
        )
    }

    /**
     * Starts or refreshes the single foreground 30-second reminder loop for [MainActivity].
     * Replacing callbacks and cancelling any prior pending runnable prevents duplicate timers
     * across rotation, recreation, or app restart.
     */
    @Synchronized
    fun startForegroundReminderLoop(
        context: Context,
        onReminderDue: (EscalatedReminderState) -> Unit,
        onRecovered: (() -> Unit)? = null
    ) {
        val appCtx = context.applicationContext ?: context
        isAppInForeground = true
        onEscalatedReminderDueCallback = onReminderDue
        onEscalatedRecoveryCallback = onRecovered

        escalatedReminderRunnable?.let { mainHandler?.removeCallbacks(it) }
        escalatedReminderRunnable = null

        val nowMs = System.currentTimeMillis()
        val state = getEscalatedReminderState(appCtx, nowMs)
        if (state.isAccessibilityEnabled) {
            onRecovered?.invoke()
            return
        }
        if (!state.isEscalatedModeActive) {
            return
        }

        if (state.shouldShowReminderNow) {
            nextEscalatedReminderDueAtMs = nowMs + ESCALATED_REMINDER_INTERVAL_MS
            onReminderDue(state.copy(nextReminderDueAtMs = nextEscalatedReminderDueAtMs))
            scheduleNextEscalatedCheck(appCtx, ESCALATED_REMINDER_INTERVAL_MS)
        } else {
            val delayMs = (state.nextReminderDueAtMs - nowMs).coerceIn(1_000L, ESCALATED_REMINDER_INTERVAL_MS)
            scheduleNextEscalatedCheck(appCtx, delayMs)
        }
    }

    @Synchronized
    private fun scheduleNextEscalatedCheck(appCtx: Context, delayMs: Long) {
        escalatedReminderRunnable?.let { mainHandler?.removeCallbacks(it) }
        val runnable = Runnable {
            synchronized(this@AccessibilityLifecycleCoordinator) {
                if (!isAppInForeground) return@Runnable
                val nowMs = System.currentTimeMillis()
                val state = getEscalatedReminderState(appCtx, nowMs)
                if (state.isAccessibilityEnabled) {
                    onEscalatedRecoveryCallback?.invoke()
                    return@Runnable
                }
                if (!state.isEscalatedModeActive) {
                    return@Runnable
                }
                if (state.shouldShowReminderNow) {
                    nextEscalatedReminderDueAtMs = nowMs + ESCALATED_REMINDER_INTERVAL_MS
                    onEscalatedReminderDueCallback?.invoke(
                        state.copy(nextReminderDueAtMs = nextEscalatedReminderDueAtMs)
                    )
                    scheduleNextEscalatedCheck(appCtx, ESCALATED_REMINDER_INTERVAL_MS)
                } else {
                    val remaining = (state.nextReminderDueAtMs - nowMs).coerceIn(1_000L, ESCALATED_REMINDER_INTERVAL_MS)
                    scheduleNextEscalatedCheck(appCtx, remaining)
                }
            }
        }
        escalatedReminderRunnable = runnable
        mainHandler?.postDelayed(runnable, delayMs.coerceIn(1_000L, ESCALATED_REMINDER_INTERVAL_MS))
    }

    /**
     * Pauses the foreground 30-second reminder loop when StrictRecords is backgrounded.
     * Never force-launches Activities while backgrounded.
     */
    @Synchronized
    fun pauseForegroundReminderLoop() {
        isAppInForeground = false
        escalatedReminderRunnable?.let { mainHandler?.removeCallbacks(it) }
        escalatedReminderRunnable = null
    }

    /**
     * Handles Dismiss/Snooze on the 30-second reminder dialog.
     * Rechecks actual Accessibility status first: if enabled, clears state and enables Dismiss;
     * if still disabled, snoozes for at most 30 seconds and reschedules if in foreground.
     */
    @Synchronized
    fun onEscalatedReminderDismissed(context: Context): EscalatedReminderState {
        val appCtx = context.applicationContext ?: context
        val nowMs = System.currentTimeMillis()
        val state = getEscalatedReminderState(appCtx, nowMs)
        if (state.isAccessibilityEnabled) {
            onEscalatedRecoveryCallback?.invoke()
            return state
        }
        if (state.isEscalatedModeActive) {
            nextEscalatedReminderDueAtMs = nowMs + ESCALATED_REMINDER_INTERVAL_MS
            if (isAppInForeground) {
                scheduleNextEscalatedCheck(appCtx, ESCALATED_REMINDER_INTERVAL_MS)
            }
            return state.copy(
                shouldShowReminderNow = false,
                nextReminderDueAtMs = nextEscalatedReminderDueAtMs,
                canDismissPermanently = false
            )
        }
        return state
    }

    @Synchronized
    fun onEscalatedReminderShown(nowMs: Long = System.currentTimeMillis()) {
        nextEscalatedReminderDueAtMs = nowMs + ESCALATED_REMINDER_INTERVAL_MS
    }

    private fun overlayController(): OverlayController =
        customOverlayController ?: DefaultOverlayController()

    private fun envAdapter(): EnvironmentAdapter =
        customEnvironmentAdapter ?: DefaultEnvironmentAdapter()

    fun buildMissingOverlayInstructions(context: Context): List<String> {
        if (envAdapter().canDrawOverlays(context)) return emptyList()
        return listOf(
            "1. Tap \"Allow Display Over Other Apps\" to open Android's Appear on top settings.",
            "2. Select StrictRecords from the app list.",
            "3. Turn ON \"Allow display over other apps\" so the floating grace countdown can appear over other apps."
        )
    }

    fun buildOverlayPermissionIntent(context: Context): Intent {
        val pkg = runCatching { context.packageName }.getOrNull().orEmpty().ifBlank { "com.strictrecords.app" }
        return Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$pkg")
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun openOverlayPermissionSettings(context: Context): Boolean {
        val pkg = runCatching { context.packageName }.getOrNull().orEmpty().ifBlank { "com.strictrecords.app" }
        val primary = buildOverlayPermissionIntent(context)
        if (runCatching { context.startActivity(primary) }.isSuccess) return true
        val fallbackList = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (runCatching { context.startActivity(fallbackList) }.isSuccess) return true
        val appDetails = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", pkg, null)
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching { context.startActivity(appDetails) }.isSuccess
    }

    fun getPermissionHealthReport(context: Context): PermissionHealthReport {
        val env = envAdapter()
        val canDraw = env.canDrawOverlays(context)
        val canPost = env.canPostNotifications(context)
        val batteryExempt = env.isIgnoringBatteryOptimizations(context)

        val overlaySteps = if (canDraw) emptyList() else buildMissingOverlayInstructions(context)
        val notifSteps = if (canPost) {
            emptyList()
        } else {
            listOf(
                "Grant Notifications permission (POST_NOTIFICATIONS) so persistent Accessibility-Off countdown reminders stay visible on your lock screen."
            )
        }
        val batterySteps = if (batteryExempt) {
            emptyList()
        } else {
            listOf(
                "Allow Unrestricted / Ignore Battery Optimizations so background grace alarms and service checks are not delayed by the OS."
            )
        }

        return PermissionHealthReport(
            canDrawOverlays = canDraw,
            canPostNotifications = canPost,
            isIgnoringBatteryOptimizations = batteryExempt,
            overlayInstructions = overlaySteps,
            notificationInstructions = notifSteps,
            batteryInstructions = batterySteps
        )
    }

    /**
     * Synchronous startup recheck. Restores any persisted interruption countdown across process
     * restarts without resetting active deadlines or creating false penalties on transient states.
     */
    fun onAppStart(context: Context): AccessibilityCoordinatorState {
        val appCtx = context.applicationContext ?: context
        val graceStatus = AccessibilityGraceManager.checkAccessibilityState(appCtx, forceRescheduleAlarm = true)
        val reminderDecision = AccessibilityPermissionReminderManager.getCurrentDecision(appCtx)
        val detection = reminderDecision.detectionSnapshot
        val permissions = getPermissionHealthReport(appCtx)
        val overlays = overlayController()

        val isA11yEnabled = detection.state == AccessibilityServiceOperationalState.ENABLED
        AccessibilityOffCounter.recordObservedState(appCtx, isA11yEnabled)
        if (isA11yEnabled) {
            cancelEscalatedReminderSchedule()
            onEscalatedRecoveryCallback?.invoke()
        }

        val isHealthy = isA11yEnabled && !graceStatus.isInterrupted
        if (isHealthy) {
            overlays.hideAllOverlays()
        }

        return AccessibilityCoordinatorState(
            detection = detection,
            graceStatus = graceStatus,
            reminderDecision = reminderDecision,
            permissions = permissions,
            shouldShowFloatingCountdown = graceStatus.isInterrupted && permissions.canDrawOverlays && !isHealthy,
            isRestored = isHealthy
        )
    }

    /**
     * Non-blocking wrapper for [MainActivity.onCreate].
     */
    fun onAppStartAsync(context: Context) {
        val appCtx = context.applicationContext ?: context
        ResourceAwareTaskCoordinator.executeDbOrUi(
            "a11y_app_start",
            ResourceAwareTaskCoordinator.TaskPriority.P1_INTERACTIVE
        ) {
            runCatching { onAppStart(appCtx) }
                .onFailure { Log.w(TAG, "onAppStartAsync failed: ${it.message}") }
        }
    }

    /**
     * Authoritative foreground/settings-return recheck.
     * Immediately stops countdowns, cancels alarms/notifications, and removes all overlays
     * the instant Accessibility is confirmed restored.
     */
    fun onAppResumeRecheck(context: Context): AccessibilityCoordinatorState {
        val appCtx = context.applicationContext ?: context
        val overlays = overlayController()
        overlays.onReturnedToForeground(appCtx)

        val graceStatus = AccessibilityGraceManager.checkAccessibilityState(appCtx, forceRescheduleAlarm = true)
        val reminderDecision = AccessibilityPermissionReminderManager.onForegroundResumed(appCtx)
        val detection = reminderDecision.detectionSnapshot
        val permissions = getPermissionHealthReport(appCtx)

        val isA11yEnabled = detection.state == AccessibilityServiceOperationalState.ENABLED
        AccessibilityOffCounter.recordObservedState(appCtx, isA11yEnabled)
        if (isA11yEnabled) {
            cancelEscalatedReminderSchedule()
            onEscalatedRecoveryCallback?.invoke()
        }

        val isHealthy = isA11yEnabled && !graceStatus.isInterrupted
        if (isHealthy) {
            overlays.hideAllOverlays()
        }

        return AccessibilityCoordinatorState(
            detection = detection,
            graceStatus = graceStatus,
            reminderDecision = reminderDecision,
            permissions = permissions,
            shouldShowFloatingCountdown = false, // Never show out-of-app overlay over StrictRecords itself
            isRestored = isHealthy
        )
    }

    /**
     * Non-blocking wrapper for [MainActivity.onResume] so SQLite reconciliation never stalls the UI thread.
     */
    fun onAppResumeRecheckAsync(activity: Activity, onUiRefresh: (() -> Unit)? = null) {
        val appCtx = activity.applicationContext ?: activity
        overlayController().onReturnedToForeground(appCtx)
        ResourceAwareTaskCoordinator.executeDbOrUi(
            "a11y_resume_recheck",
            ResourceAwareTaskCoordinator.TaskPriority.P1_INTERACTIVE
        ) {
            val state = runCatching { onAppResumeRecheck(appCtx) }.getOrNull() ?: return@executeDbOrUi
            mainHandler?.post {
                if (activity.isFinishing || activity.isDestroyed) return@post
                if (state.isRestored) {
                    overlayController().hideAllOverlays()
                } else {
                    AccessibilityPermissionFlashCardUi.syncFlashCard(activity, state.reminderDecision) {
                        if (!activity.isFinishing && !activity.isDestroyed) {
                            onUiRefresh?.invoke()
                        }
                    }
                }
                onUiRefresh?.invoke()
            }
        }
    }

    /**
     * Called when StrictRecords moves to background (e.g., [MainActivity.onPause] delayed check).
     * Displays the singleton floating countdown overlay over other apps ONLY when
     * Accessibility/Usage Access is genuinely interrupted AND [Settings.canDrawOverlays] is granted.
     */
    fun onAppBackgrounded(context: Context): AccessibilityCoordinatorState {
        pauseForegroundReminderLoop()
        val appCtx = context.applicationContext ?: context
        val graceStatus = AccessibilityGraceManager.checkAccessibilityState(appCtx)
        val reminderDecision = AccessibilityPermissionReminderManager.getCurrentDecision(appCtx)
        val detection = reminderDecision.detectionSnapshot
        val permissions = getPermissionHealthReport(appCtx)
        val overlays = overlayController()

        val isA11yEnabled = detection.state == AccessibilityServiceOperationalState.ENABLED
        AccessibilityOffCounter.recordObservedState(appCtx, isA11yEnabled)
        if (isA11yEnabled) {
            cancelEscalatedReminderSchedule()
            onEscalatedRecoveryCallback?.invoke()
        }

        val isHealthy = isA11yEnabled && !graceStatus.isInterrupted

        val shouldShowOverlay = graceStatus.isInterrupted && permissions.canDrawOverlays

        if (isHealthy || !graceStatus.isInterrupted) {
            overlays.hideAllOverlays()
        } else if (shouldShowOverlay) {
            overlays.showCountdownOverlay(appCtx, graceStatus.effectiveCountdownMs)
        } else if (!permissions.canDrawOverlays) {
            Log.i(TAG, "Accessibility interrupted while backgrounded, but SYSTEM_ALERT_WINDOW is missing; relying on persistent notification.")
        }

        return AccessibilityCoordinatorState(
            detection = detection,
            graceStatus = graceStatus,
            reminderDecision = reminderDecision,
            permissions = permissions,
            shouldShowFloatingCountdown = shouldShowOverlay,
            isRestored = isHealthy
        )
    }

    /**
     * Called immediately from [StrictAccessibilityService.onServiceConnected].
     * Cancels active countdowns, alarms, notifications, and removes all overlays on the spot.
     */
    fun onAccessibilityServiceConnected(context: Context): AccessibilityCoordinatorState {
        val appCtx = context.applicationContext ?: context
        val overlays = overlayController()
        val graceStatus = AccessibilityGraceManager.checkAccessibilityState(appCtx)
        val reminderDecision = AccessibilityPermissionReminderManager.onServiceLifecycleChanged(appCtx)
        val detection = reminderDecision.detectionSnapshot
        val permissions = getPermissionHealthReport(appCtx)

        val isA11yEnabled = detection.state == AccessibilityServiceOperationalState.ENABLED
        AccessibilityOffCounter.recordObservedState(appCtx, isA11yEnabled)
        if (isA11yEnabled) {
            cancelEscalatedReminderSchedule()
            onEscalatedRecoveryCallback?.invoke()
        }

        val isHealthy = !graceStatus.isInterrupted && isA11yEnabled
        if (isHealthy) {
            overlays.hideAllOverlays()
        } else {
            // Accessibility itself reconnected; dismiss any Accessibility-specific flash card/warning even if Usage Access is still missing
            overlays.dismissInAppFlashCard()
            runCatching { AccessibilityWarningOverlay.hide() }
        }

        return AccessibilityCoordinatorState(
            detection = detection,
            graceStatus = graceStatus,
            reminderDecision = reminderDecision,
            permissions = permissions,
            shouldShowFloatingCountdown = graceStatus.isInterrupted && permissions.canDrawOverlays,
            isRestored = isHealthy
        )
    }

    /**
     * Called from [StrictAccessibilityService.onUnbind] / [StrictAccessibilityService.onDestroy].
     * Evaluates whether the disconnection is a genuine user-disabled state or a transient binder
     * restart, and avoids showing overlays or deducting points on transient unbinds.
     */
    fun onAccessibilityServiceDisconnected(context: Context): AccessibilityCoordinatorState {
        val appCtx = context.applicationContext ?: context
        val overlays = overlayController()
        val graceStatus = AccessibilityGraceManager.checkAccessibilityState(appCtx)
        val reminderDecision = AccessibilityPermissionReminderManager.onServiceLifecycleChanged(appCtx)
        val detection = reminderDecision.detectionSnapshot
        val permissions = getPermissionHealthReport(appCtx)

        val isA11yEnabled = detection.state == AccessibilityServiceOperationalState.ENABLED
        AccessibilityOffCounter.recordObservedState(appCtx, isA11yEnabled)

        val shouldShowOverlay = graceStatus.isInterrupted && permissions.canDrawOverlays
        if (shouldShowOverlay) {
            overlays.showCountdownOverlay(appCtx, graceStatus.effectiveCountdownMs)
        }

        return AccessibilityCoordinatorState(
            detection = detection,
            graceStatus = graceStatus,
            reminderDecision = reminderDecision,
            permissions = permissions,
            shouldShowFloatingCountdown = shouldShowOverlay,
            isRestored = false
        )
    }
}
