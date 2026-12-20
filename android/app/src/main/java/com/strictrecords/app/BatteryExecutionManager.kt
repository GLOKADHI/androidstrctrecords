@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import android.os.PowerManager
import android.os.SystemClock
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Centralized 3-mode battery & background execution controller for StrictRecords.
 *
 * - [ExecutionMode.ACTIVE_USER]: UI visible & unlocked — normal interactive updates and animations.
 * - [ExecutionMode.LOCKED_IDLE]: Screen locked or app backgrounded with no active Strict Session —
 *   suspends decorative animations, polling, continuous sensors, and nonessential network/location.
 * - [ExecutionMode.STRICT_SESSION_ACTIVE]: Explicitly active Strict Session or verification flow —
 *   enables only required monitoring and releases immediately when the session ends.
 */
object BatteryExecutionManager {

    enum class ExecutionMode(val label: String) {
        ACTIVE_USER("Active User Mode"),
        LOCKED_IDLE("Locked / Idle Mode"),
        STRICT_SESSION_ACTIVE("Strict Session / Active Verification Mode")
    }

    data class DiagnosticSnapshot(
        val executionMode: ExecutionMode,
        val accessibilityState: String,
        val lastBackgroundOperation: String,
        val lastSyncAtMs: Long,
        val lastSyncDurationMs: Long,
        val lastLocationDurationMs: Long,
        val wakeLockAcquireCount: Int,
        val debouncedAccessibilityEvents: Int,
        val failedWorkerRetries: Int,
        val cameraOrMicActive: Boolean,
        val deviceInteractive: Boolean
    )

    private val uiForeground = AtomicBoolean(false)
    private val screenLocked = AtomicBoolean(false)
    private val strictSessionActive = AtomicBoolean(false)
    private val activeVerificationRunning = AtomicBoolean(false)
    private val cameraOrMicActive = AtomicBoolean(false)

    private val wakeLockAcquireCount = AtomicInteger(0)
    private val debouncedAccessibilityEvents = AtomicInteger(0)
    private val failedWorkerRetries = AtomicInteger(0)
    private val lastSyncAtMs = AtomicLong(0L)
    private val lastSyncDurationMs = AtomicLong(0L)
    private val lastLocationDurationMs = AtomicLong(0L)
    private val lastBackgroundOperation = AtomicReference("Idle")

    // Accessibility event debouncing state (last package, eventType, elapsedRealtime)
    private val lastAccKey = AtomicReference("")
    private val lastAccEventAtMs = AtomicLong(-10_000L)

    fun setUiForeground(foreground: Boolean) {
        uiForeground.set(foreground)
        ResourceAwareTaskCoordinator.onAppForegroundChanged(foreground)
    }

    internal fun syncUiForegroundFromCoordinator(foreground: Boolean) {
        uiForeground.set(foreground)
    }

    fun setScreenLocked(locked: Boolean) {
        screenLocked.set(locked)
        ResourceAwareTaskCoordinator.onScreenLockedChanged(locked)
        if (!locked && uiForeground.get()) {
            ResourceAwareTaskCoordinator.onAppForegroundChanged(true)
        }
    }

    fun setStrictSessionActive(active: Boolean) {
        strictSessionActive.set(active)
    }

    fun setActiveVerificationRunning(active: Boolean) {
        activeVerificationRunning.set(active)
    }

    fun setCameraOrMicActive(active: Boolean) {
        cameraOrMicActive.set(active)
    }

    fun currentMode(): ExecutionMode {
        return when {
            strictSessionActive.get() || activeVerificationRunning.get() -> ExecutionMode.STRICT_SESSION_ACTIVE
            uiForeground.get() && !screenLocked.get() -> ExecutionMode.ACTIVE_USER
            else -> ExecutionMode.LOCKED_IDLE
        }
    }

    fun shouldRunUiAnimations(): Boolean = currentMode() == ExecutionMode.ACTIVE_USER

    fun shouldAllowBackgroundPolling(): Boolean = currentMode() != ExecutionMode.LOCKED_IDLE

    /**
     * Debounces rapid identical accessibility events for the same package & event type
     * so StrictAccessibilityService avoids redundant node-tree traversals and DB/network writes.
     */
    fun shouldProcessAccessibilityEvent(
        packageName: String,
        eventType: Int,
        debounceWindowMs: Long = 350L,
        nowElapsedMs: Long = SystemClock.elapsedRealtime()
    ): Boolean {
        val key = "$packageName:$eventType"
        val prevKey = lastAccKey.get()
        val prevMs = lastAccEventAtMs.get()
        if (key == prevKey && (nowElapsedMs - prevMs) < debounceWindowMs) {
            debouncedAccessibilityEvents.incrementAndGet()
            return false
        }
        lastAccKey.set(key)
        lastAccEventAtMs.set(nowElapsedMs)
        return true
    }

    fun recordWakeLockAcquired(reason: String) {
        wakeLockAcquireCount.incrementAndGet()
        lastBackgroundOperation.set("WakeLock: $reason")
    }

    fun recordBackgroundSync(durationMs: Long, operation: String = "Cloud delta sync") {
        lastSyncAtMs.set(System.currentTimeMillis())
        lastSyncDurationMs.set(durationMs.coerceAtLeast(0L))
        lastBackgroundOperation.set(operation)
    }

    fun recordLocationRequest(durationMs: Long) {
        lastLocationDurationMs.set(durationMs.coerceAtLeast(0L))
        lastBackgroundOperation.set("Bounded location fix (${durationMs}ms)")
    }

    fun recordWorkerRetryFailure(workerName: String) {
        failedWorkerRetries.incrementAndGet()
        lastBackgroundOperation.set("Retry scheduled: $workerName")
    }

    fun captureDiagnostics(context: Context): DiagnosticSnapshot {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val interactive = runCatching { pm?.isInteractive ?: true }.getOrDefault(true)
        val accState = StrictCollectionManager.evaluateAccessibilityHealth(context).label
        return DiagnosticSnapshot(
            executionMode = currentMode(),
            accessibilityState = accState,
            lastBackgroundOperation = lastBackgroundOperation.get(),
            lastSyncAtMs = lastSyncAtMs.get(),
            lastSyncDurationMs = lastSyncDurationMs.get(),
            lastLocationDurationMs = lastLocationDurationMs.get(),
            wakeLockAcquireCount = wakeLockAcquireCount.get(),
            debouncedAccessibilityEvents = debouncedAccessibilityEvents.get(),
            failedWorkerRetries = failedWorkerRetries.get(),
            cameraOrMicActive = cameraOrMicActive.get(),
            deviceInteractive = interactive
        )
    }

    /**
     * Generates a privacy-safe diagnostic report (contains no evidence paths, photos, or tokens).
     */
    fun buildDiagnosticReport(context: Context): String {
        val snap = captureDiagnostics(context)
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss 'IST'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("Asia/Kolkata")
        }
        val syncStr = if (snap.lastSyncAtMs > 0L) fmt.format(Date(snap.lastSyncAtMs)) else "Not recorded"
        return buildString {
            appendLine("StrictRecords Battery & Performance Diagnostic Report")
            appendLine("Execution Mode: ${snap.executionMode.label}")
            appendLine("Accessibility Service: ${snap.accessibilityState}")
            appendLine("Device Interactive: ${snap.deviceInteractive}")
            appendLine("Camera / Mic Active: ${snap.cameraOrMicActive}")
            appendLine("Last Background Operation: ${snap.lastBackgroundOperation}")
            appendLine("Last Synchronization: $syncStr (${snap.lastSyncDurationMs} ms)")
            appendLine("Last Location Fix Duration: ${snap.lastLocationDurationMs} ms")
            appendLine("WakeLock Acquisitions (Session): ${snap.wakeLockAcquireCount}")
            appendLine("Debounced Accessibility Events: ${snap.debouncedAccessibilityEvents}")
            append("Failed Worker Retries: ${snap.failedWorkerRetries}")
        }
    }

    internal fun resetForTesting() {
        uiForeground.set(false)
        screenLocked.set(false)
        strictSessionActive.set(false)
        activeVerificationRunning.set(false)
        cameraOrMicActive.set(false)
        wakeLockAcquireCount.set(0)
        debouncedAccessibilityEvents.set(0)
        failedWorkerRetries.set(0)
        lastSyncAtMs.set(0L)
        lastSyncDurationMs.set(0L)
        lastLocationDurationMs.set(0L)
        lastBackgroundOperation.set("Idle")
        lastAccKey.set("")
        lastAccEventAtMs.set(-10_000L)
    }
}
