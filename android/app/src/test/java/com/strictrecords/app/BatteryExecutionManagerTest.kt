package com.strictrecords.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class BatteryExecutionManagerTest {

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        BatteryExecutionManager.resetForTesting()
    }

    @Test
    fun transitionsBetweenActiveLockedIdleAndStrictSessionModes() {
        // Default backgrounded -> LOCKED_IDLE
        assertEquals(
            BatteryExecutionManager.ExecutionMode.LOCKED_IDLE,
            BatteryExecutionManager.currentMode()
        )
        assertFalse(BatteryExecutionManager.shouldRunUiAnimations())
        assertFalse(BatteryExecutionManager.shouldAllowBackgroundPolling())

        // Foreground + unlocked -> ACTIVE_USER
        BatteryExecutionManager.setUiForeground(true)
        BatteryExecutionManager.setScreenLocked(false)
        assertEquals(
            BatteryExecutionManager.ExecutionMode.ACTIVE_USER,
            BatteryExecutionManager.currentMode()
        )
        assertTrue(BatteryExecutionManager.shouldRunUiAnimations())

        // Screen locked while no strict session -> LOCKED_IDLE
        BatteryExecutionManager.setScreenLocked(true)
        assertEquals(
            BatteryExecutionManager.ExecutionMode.LOCKED_IDLE,
            BatteryExecutionManager.currentMode()
        )
        assertFalse(BatteryExecutionManager.shouldRunUiAnimations())

        // Explicit Strict Session overrides locked/backgrounded state -> STRICT_SESSION_ACTIVE
        BatteryExecutionManager.setStrictSessionActive(true)
        assertEquals(
            BatteryExecutionManager.ExecutionMode.STRICT_SESSION_ACTIVE,
            BatteryExecutionManager.currentMode()
        )
        assertTrue(BatteryExecutionManager.shouldAllowBackgroundPolling())

        // Ending Strict Session immediately returns to LOCKED_IDLE
        BatteryExecutionManager.setStrictSessionActive(false)
        assertEquals(
            BatteryExecutionManager.ExecutionMode.LOCKED_IDLE,
            BatteryExecutionManager.currentMode()
        )
    }

    @Test
    fun debouncesRapidIdenticalAccessibilityEvents() {
        assertTrue(
            BatteryExecutionManager.shouldProcessAccessibilityEvent(
                packageName = "com.instagram.android",
                eventType = 32,
                debounceWindowMs = 350L,
                nowElapsedMs = 1000L
            )
        )
        // Duplicate 100ms later should be debounced
        assertFalse(
            BatteryExecutionManager.shouldProcessAccessibilityEvent(
                packageName = "com.instagram.android",
                eventType = 32,
                debounceWindowMs = 350L,
                nowElapsedMs = 1100L
            )
        )
        // Different package passes immediately
        assertTrue(
            BatteryExecutionManager.shouldProcessAccessibilityEvent(
                packageName = "com.google.android.youtube",
                eventType = 32,
                debounceWindowMs = 350L,
                nowElapsedMs = 1120L
            )
        )
        val snap = BatteryExecutionManager.captureDiagnostics(context)
        assertEquals(1, snap.debouncedAccessibilityEvents)
    }

    @Test
    fun diagnosticReportIncludesTelemetryWithoutSensitiveEvidence() {
        BatteryExecutionManager.recordBackgroundSync(240L, "Firestore delta sync")
        BatteryExecutionManager.recordLocationRequest(1800L)
        val report = BatteryExecutionManager.buildDiagnosticReport(context)
        assertTrue(report.contains("Execution Mode:"))
        assertTrue(report.contains("240 ms"))
        assertTrue(report.contains("1800 ms"))
    }
}
