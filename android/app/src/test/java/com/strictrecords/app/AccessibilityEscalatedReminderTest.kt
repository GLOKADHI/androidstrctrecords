package com.strictrecords.app

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AccessibilityEscalatedReminderTest {

    private class InMemorySharedPreferences : SharedPreferences {
        private val data = mutableMapOf<String, Any?>()

        override fun getAll(): MutableMap<String, *> = data.toMutableMap()
        override fun getString(key: String?, defValue: String?): String? = data[key] as? String ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int = data[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = data[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = data[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = data[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = data.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = mutableMapOf<String, Any?>()
            private var clearAll = false

            override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }
            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = this
            override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }
            override fun putLong(key: String?, value: Long): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }
            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }
            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }
            override fun remove(key: String?): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = null
            }
            override fun clear(): SharedPreferences.Editor = apply { clearAll = true }
            override fun commit(): Boolean {
                apply()
                return true
            }
            override fun apply() {
                if (clearAll) data.clear()
                for ((k, v) in pending) {
                    if (v == null) data.remove(k) else data[k] = v
                }
            }
        }
    }

    private lateinit var mockContext: Context
    private lateinit var graceStore: AccessibilityGraceManager.InMemoryGraceStore
    private lateinit var reminderStore: SwarmAccessibilityReminderTest.InMemoryReminderStore
    private lateinit var testClock: SwarmAccessibilityReminderTest.TestClock
    private lateinit var serviceChecker: SwarmAccessibilityReminderTest.TestServiceChecker
    private lateinit var ledgerWriter: SwarmAccessibilityReminderTest.TestLedgerWriter
    private lateinit var alarmScheduler: SwarmAccessibilityReminderTest.TestAlarmScheduler
    private lateinit var notificationPoster: SwarmAccessibilityReminderTest.TestNotificationPoster

    private fun currentSnapshotFromChecker(): AccessibilityDetectionSnapshot {
        return if (serviceChecker.enabledInSettings) {
            StrictAccessibilityServiceDetector.classifyState(
                settingsReadOk = true,
                accessibilityEnabledSetting = 1,
                matchesInSettingsSecure = true,
                managerReadOk = true,
                matchesInAccessibilityManager = true,
                serviceOperational = serviceChecker.serviceConnected,
                targetComponentFlattened = "com.strictrecords.app/com.strictrecords.app.StrictAccessibilityService"
            )
        } else {
            StrictAccessibilityServiceDetector.classifyState(
                settingsReadOk = true,
                accessibilityEnabledSetting = 0,
                matchesInSettingsSecure = false,
                managerReadOk = true,
                matchesInAccessibilityManager = false,
                serviceOperational = false,
                targetComponentFlattened = "com.strictrecords.app/com.strictrecords.app.StrictAccessibilityService"
            )
        }
    }

    @Before
    fun setUp() {
        val prefsMap = mutableMapOf<String, InMemorySharedPreferences>()
        mockContext = object : ContextWrapper(null) {
            override fun getApplicationContext(): Context = this
            override fun getPackageName(): String = "com.strictrecords.app"
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
                return prefsMap.getOrPut(name ?: "default") { InMemorySharedPreferences() }
            }
        }

        graceStore = AccessibilityGraceManager.InMemoryGraceStore()
        reminderStore = SwarmAccessibilityReminderTest.InMemoryReminderStore()
        testClock = SwarmAccessibilityReminderTest.TestClock(wallMs = System.currentTimeMillis())
        serviceChecker = SwarmAccessibilityReminderTest.TestServiceChecker()
        ledgerWriter = SwarmAccessibilityReminderTest.TestLedgerWriter()
        alarmScheduler = SwarmAccessibilityReminderTest.TestAlarmScheduler()
        notificationPoster = SwarmAccessibilityReminderTest.TestNotificationPoster()

        AccessibilityGraceManager.setStoreForTesting(graceStore)
        AccessibilityGraceManager.setClockForTesting(testClock)
        AccessibilityGraceManager.setServiceStatusCheckerForTesting(serviceChecker)
        AccessibilityGraceManager.setLedgerWriterForTesting(ledgerWriter)
        AccessibilityGraceManager.setAlarmSchedulerForTesting(alarmScheduler)
        AccessibilityGraceManager.setNotificationPosterForTesting(notificationPoster)

        AccessibilityPermissionReminderManager.setStoreForTesting(reminderStore)
        AccessibilityPermissionReminderManager.setInspectorForTesting { currentSnapshotFromChecker() }
    }

    @After
    fun tearDown() {
        AccessibilityLifecycleCoordinator.pauseForegroundReminderLoop()
        AccessibilityGraceManager.resetForTesting()
        AccessibilityPermissionReminderManager.resetForTesting()
        AccessibilityLifecycleCoordinator.resetForTesting()
    }

    private fun triggerConfirmedDisableEvents(count: Int) {
        // Initial observed enabled state
        AccessibilityOffCounter.recordObservedState(mockContext, isEnabled = true, nowMs = testClock.wallMs)
        repeat(count) {
            testClock.advance(1_000L)
            AccessibilityOffCounter.recordObservedState(mockContext, isEnabled = false, nowMs = testClock.wallMs)
            testClock.advance(1_000L)
            AccessibilityOffCounter.recordObservedState(mockContext, isEnabled = true, nowMs = testClock.wallMs)
        }
    }

    @Test
    fun `trigger activates only when exceeding 10 confirmed disable events and preserves counters`() {
        triggerConfirmedDisableEvents(10)
        val atTen = AccessibilityOffCounter.recordObservedState(mockContext, isEnabled = false, nowMs = testClock.wallMs)
        // 10th disable -> 11th? Wait: triggerConfirmedDisableEvents(10) ended with isEnabled=true,
        // so recording isEnabled=false here is the 11th disable. Let's check 10th first.
        assertEquals(11, atTen.disabledToday)
        assertEquals(11, atTen.lifetimeDisabled)
        assertTrue(atTen.exceedsDailyThreshold)
    }

    @Test
    fun `exactly 10 confirmed disable events does not activate escalated mode`() {
        AccessibilityOffCounter.recordObservedState(mockContext, isEnabled = true, nowMs = testClock.wallMs)
        repeat(9) {
            testClock.advance(1_000L)
            AccessibilityOffCounter.recordObservedState(mockContext, isEnabled = false, nowMs = testClock.wallMs)
            testClock.advance(1_000L)
            AccessibilityOffCounter.recordObservedState(mockContext, isEnabled = true, nowMs = testClock.wallMs)
        }
        testClock.advance(1_000L)
        val atTen = AccessibilityOffCounter.recordObservedState(mockContext, isEnabled = false, nowMs = testClock.wallMs)
        assertEquals(10, atTen.disabledToday)
        assertEquals(10, atTen.lifetimeDisabled)
        assertFalse(atTen.exceedsDailyThreshold)

        serviceChecker.enabledInSettings = false
        serviceChecker.serviceConnected = false
        val state = AccessibilityLifecycleCoordinator.getEscalatedReminderState(mockContext, testClock.wallMs)
        assertFalse(state.isEscalatedModeActive)
        assertFalse(state.shouldShowReminderNow)
        assertEquals(0, ledgerWriter.penaltyTxIds.size)
        assertEquals(100, ledgerWriter.score)
    }

    @Test
    fun `escalated 30s reminder mode snoozes on dismiss and reappears within 30s while disabled`() {
        assertEquals(30_000L, AccessibilityLifecycleCoordinator.ESCALATED_REMINDER_INTERVAL_MS)
        triggerConfirmedDisableEvents(11)

        serviceChecker.enabledInSettings = false
        serviceChecker.serviceConnected = false
        AccessibilityLifecycleCoordinator.startForegroundReminderLoop(
            context = mockContext,
            onReminderDue = {},
            onRecovered = {}
        )

        val initialState = AccessibilityLifecycleCoordinator.getEscalatedReminderState(
            mockContext,
            System.currentTimeMillis() + 35_000L
        )
        assertTrue(initialState.isEscalatedModeActive)
        assertFalse(initialState.isAccessibilityEnabled)
        assertTrue(initialState.shouldShowReminderNow)
        assertFalse(initialState.canDismissPermanently)

        // Dismiss while still disabled -> snoozes for 30s
        val dismissed = AccessibilityLifecycleCoordinator.onEscalatedReminderDismissed(mockContext)
        assertFalse(dismissed.canDismissPermanently)
        assertFalse(dismissed.shouldShowReminderNow)

        // Before 30s, still snoozed
        val before30s = AccessibilityLifecycleCoordinator.getEscalatedReminderState(
            mockContext,
            dismissed.nextReminderDueAtMs - 1_000L
        )
        assertFalse(before30s.shouldShowReminderNow)

        // At 30s, reminder is due again
        val at30s = AccessibilityLifecycleCoordinator.getEscalatedReminderState(
            mockContext,
            dismissed.nextReminderDueAtMs
        )
        assertTrue(at30s.shouldShowReminderNow)
        assertEquals(0, ledgerWriter.penaltyTxIds.size)
        assertEquals(100, ledgerWriter.score)
    }

    @Test
    fun `enabling accessibility immediately cancels reminder schedule and enables dismiss`() {
        triggerConfirmedDisableEvents(11)
        serviceChecker.enabledInSettings = false
        serviceChecker.serviceConnected = false

        val active = AccessibilityLifecycleCoordinator.getEscalatedReminderState(mockContext, testClock.wallMs)
        assertTrue(active.isEscalatedModeActive)
        assertFalse(active.canDismissPermanently)

        // User re-enables Accessibility
        serviceChecker.enabledInSettings = true
        serviceChecker.serviceConnected = true

        val recovered = AccessibilityLifecycleCoordinator.getEscalatedReminderState(mockContext, testClock.wallMs)
        assertTrue(recovered.isAccessibilityEnabled)
        assertFalse(recovered.isEscalatedModeActive)
        assertFalse(recovered.shouldShowReminderNow)
        assertTrue(recovered.canDismissPermanently)

        val afterDismiss = AccessibilityLifecycleCoordinator.onEscalatedReminderDismissed(mockContext)
        assertTrue(afterDismiss.canDismissPermanently)
        assertFalse(afterDismiss.isEscalatedModeActive)
        assertEquals(0, ledgerWriter.penaltyTxIds.size)
        assertEquals(100, ledgerWriter.score)
    }

    @Test
    fun `backgrounding pauses foreground reminder loop without deducting points`() {
        triggerConfirmedDisableEvents(11)
        serviceChecker.enabledInSettings = false
        serviceChecker.serviceConnected = false

        AccessibilityLifecycleCoordinator.startForegroundReminderLoop(
            context = mockContext,
            onReminderDue = {},
            onRecovered = {}
        )
        AccessibilityLifecycleCoordinator.pauseForegroundReminderLoop()

        val state = AccessibilityLifecycleCoordinator.getEscalatedReminderState(mockContext, testClock.wallMs)
        assertTrue(state.isEscalatedModeActive)
        assertEquals(0, ledgerWriter.penaltyTxIds.size)
        assertEquals(100, ledgerWriter.score)
    }
}
