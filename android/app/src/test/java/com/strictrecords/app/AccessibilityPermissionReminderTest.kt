package com.strictrecords.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AccessibilityPermissionReminderTest {

    private class InMemoryReminderStateStore : AccessibilityReminderStateStore {
        private val bools = mutableMapOf<String, Boolean>()
        private val strings = mutableMapOf<String, String>()
        private val ints = mutableMapOf<String, Int>()
        private val longs = mutableMapOf<String, Long>()

        override fun getBoolean(key: String, defaultValue: Boolean): Boolean = bools[key] ?: defaultValue
        override fun putBoolean(key: String, value: Boolean) { bools[key] = value }
        override fun getString(key: String, defaultValue: String): String = strings[key] ?: defaultValue
        override fun putString(key: String, value: String) { strings[key] = value }
        override fun getInt(key: String, defaultValue: Int): Int = ints[key] ?: defaultValue
        override fun putInt(key: String, value: Int) { ints[key] = value }
        override fun getLong(key: String, defaultValue: Long): Long = longs[key] ?: defaultValue
        override fun putLong(key: String, value: Long) { longs[key] = value }
    }

    private val strictPkg = "com.strictrecords.app"
    private val strictCls = "com.strictrecords.app.StrictAccessibilityService"
    private val strictComponent = "$strictPkg/$strictCls"

    private fun disabledSnapshot(): AccessibilityDetectionSnapshot =
        StrictAccessibilityServiceDetector.classifyState(
            settingsReadOk = true,
            accessibilityEnabledSetting = 0,
            matchesInSettingsSecure = false,
            managerReadOk = true,
            matchesInAccessibilityManager = false,
            serviceOperational = false,
            targetComponentFlattened = strictComponent
        )

    private fun enabledOperationalSnapshot(): AccessibilityDetectionSnapshot =
        StrictAccessibilityServiceDetector.classifyState(
            settingsReadOk = true,
            accessibilityEnabledSetting = 1,
            matchesInSettingsSecure = true,
            managerReadOk = true,
            matchesInAccessibilityManager = true,
            serviceOperational = true,
            targetComponentFlattened = strictComponent
        )

    private fun enabledNotOperationalSnapshot(): AccessibilityDetectionSnapshot =
        StrictAccessibilityServiceDetector.classifyState(
            settingsReadOk = true,
            accessibilityEnabledSetting = 1,
            matchesInSettingsSecure = true,
            managerReadOk = true,
            matchesInAccessibilityManager = true,
            serviceOperational = false,
            targetComponentFlattened = strictComponent
        )

    @Test
    fun scenario1_firstAdminLogin_withAccessibilityDisabled_showsReminderOncePerDeviceAccount() {
        val store = InMemoryReminderStateStore()
        val controller = AccessibilityPermissionReminderController(store)

        val firstDecision = controller.onFirstAdminLoginSuccess("admin_lokesh", "pixel_dev_1", disabledSnapshot())
        assertTrue(firstDecision.shouldShowFlashCard)
        assertTrue(firstDecision.pendingReminder)
        assertEquals(AccessibilityServiceOperationalState.DISABLED, firstDecision.state)
        assertEquals(ReminderTriggerReason.FIRST_ADMIN_LOGIN, firstDecision.triggerReason)
        assertEquals(30, firstDecision.countdownSecondsRemaining)
        assertTrue(controller.isFirstAdminLoginCompleted("admin_lokesh", "pixel_dev_1"))

        // Dismiss via Remind Me Later and perform a second admin login on same account+device: must not re-open flash popup
        controller.onRemindLaterClicked(disabledSnapshot())
        val secondDecision = controller.onFirstAdminLoginSuccess("admin_lokesh", "pixel_dev_1", disabledSnapshot())
        assertFalse(secondDecision.shouldShowFlashCard)
        assertTrue(secondDecision.pendingReminder)
    }

    @Test
    fun scenario2_firstAdminLogin_withAccessibilityEnabled_doesNotShowReminder() {
        val store = InMemoryReminderStateStore()
        val controller = AccessibilityPermissionReminderController(store)

        val decision = controller.onFirstAdminLoginSuccess("admin_lokesh", "pixel_dev_1", enabledOperationalSnapshot())
        assertFalse(decision.shouldShowFlashCard)
        assertFalse(decision.pendingReminder)
        assertEquals(AccessibilityServiceOperationalState.ENABLED, decision.state)
        assertTrue(controller.isFirstAdminLoginCompleted("admin_lokesh", "pixel_dev_1"))
    }

    @Test
    fun scenario3_pointsResetToZero_withAccessibilityDisabled_showsReminderAndDeduplicatesSameTx() {
        val store = InMemoryReminderStateStore()
        val controller = AccessibilityPermissionReminderController(store)

        // Never show before points reset is confirmed
        val unconfirmed = controller.onPointsResetConfirmed("tx_001", balanceRefreshedToZero = false, disabledSnapshot())
        assertFalse(unconfirmed.shouldShowFlashCard)

        // Confirmed reset triggers reminder
        val confirmed = controller.onPointsResetConfirmed("tx_001", balanceRefreshedToZero = true, disabledSnapshot())
        assertTrue(confirmed.shouldShowFlashCard)
        assertTrue(confirmed.pendingReminder)
        assertEquals(ReminderTriggerReason.POINTS_RESET_ZERO, confirmed.triggerReason)

        // User dismisses flash card; retrying exact same reset transaction must not duplicate popup
        controller.onRemindLaterClicked(disabledSnapshot())
        val duplicate = controller.onPointsResetConfirmed("tx_001", balanceRefreshedToZero = true, disabledSnapshot())
        assertFalse(duplicate.shouldShowFlashCard)

        // A genuinely new reset transaction does trigger the reminder again if still disabled
        val nextReset = controller.onPointsResetConfirmed("tx_002", balanceRefreshedToZero = true, disabledSnapshot())
        assertTrue(nextReset.shouldShowFlashCard)
    }

    @Test
    fun scenario4_pointsResetToZero_withAccessibilityEnabled_doesNotShowReminder() {
        val store = InMemoryReminderStateStore()
        val controller = AccessibilityPermissionReminderController(store)

        val decision = controller.onPointsResetConfirmed("tx_100", balanceRefreshedToZero = true, enabledOperationalSnapshot())
        assertFalse(decision.shouldShowFlashCard)
        assertFalse(decision.pendingReminder)
        assertEquals(AccessibilityServiceOperationalState.ENABLED, decision.state)
    }

    @Test
    fun scenario5_userEnablesServiceFromReminder_pausesDuringSettingsAndActivatesWhenOperational() {
        val store = InMemoryReminderStateStore()
        val controller = AccessibilityPermissionReminderController(store)

        controller.onFirstAdminLoginSuccess("admin_lokesh", "pixel_dev_1", disabledSnapshot())

        // Tapping Enable Accessibility pauses countdown before opening Android Settings
        val onClickSettings = controller.onEnableAccessibilityClicked(disabledSnapshot())
        assertTrue(onClickSettings.countdownPaused)
        assertTrue(onClickSettings.shouldShowFlashCard)

        // Returning from Settings without actually turning it on must NOT assume granted
        val backStillDisabled = controller.onForegroundResumed(disabledSnapshot())
        assertFalse(backStillDisabled.countdownPaused)
        assertTrue(backStillDisabled.returnedStillDisabled)
        assertEquals(AccessibilityServiceOperationalState.DISABLED, backStillDisabled.state)

        // Returning with Settings enabled but service binder inactive -> ENABLED_BUT_NOT_OPERATIONAL (never falsely Active)
        val notOperational = controller.onForegroundResumed(enabledNotOperationalSnapshot())
        assertEquals(AccessibilityServiceOperationalState.ENABLED_BUT_NOT_OPERATIONAL, notOperational.state)
        assertTrue(notOperational.pendingReminder)

        // Once StrictAccessibilityService connects operationally -> pending reminder clears & Active
        val active = controller.onForegroundResumed(enabledOperationalSnapshot())
        assertEquals(AccessibilityServiceOperationalState.ENABLED, active.state)
        assertFalse(active.shouldShowFlashCard)
        assertFalse(active.pendingReminder)
    }

    @Test
    fun scenario6_userDeclinesPermission_dismissesFlashCardAndRetainsPersistentReminder() {
        val store = InMemoryReminderStateStore()
        val controller = AccessibilityPermissionReminderController(store)

        controller.onPointsResetConfirmed("tx_decline", balanceRefreshedToZero = true, disabledSnapshot())
        val afterLater = controller.onRemindLaterClicked(disabledSnapshot())

        assertFalse(afterLater.shouldShowFlashCard)
        assertTrue(afterLater.pendingReminder)
        assertEquals(AccessibilityServiceOperationalState.DISABLED, afterLater.state)
    }

    @Test
    fun scenario7_countdownExpiresAt30Seconds_collapsesWithoutBlocking() {
        val store = InMemoryReminderStateStore()
        val controller = AccessibilityPermissionReminderController(store)

        var decision = controller.onFirstAdminLoginSuccess("admin_lokesh", "pixel_dev_1", disabledSnapshot())
        assertEquals(30, decision.countdownSecondsRemaining)
        assertTrue(decision.shouldShowFlashCard)

        repeat(29) {
            decision = controller.tickCountdownOneSecond(disabledSnapshot())
            assertTrue(decision.shouldShowFlashCard)
        }
        assertEquals(1, decision.countdownSecondsRemaining)

        // 30th tick hits 0 and collapses cleanly to persistent dashboard card
        val expired = controller.tickCountdownOneSecond(disabledSnapshot())
        assertEquals(0, expired.countdownSecondsRemaining)
        assertTrue(expired.collapsedAfterExpiry)
        assertFalse(expired.shouldShowFlashCard)
        assertTrue(expired.pendingReminder)
    }

    @Test
    fun scenario8_appRestarts_rechecksPersistedStateAndLiveAccessibilityStatus() {
        val sharedBackingStore = InMemoryReminderStateStore()
        val session1 = AccessibilityPermissionReminderController(sharedBackingStore)
        session1.onFirstAdminLoginSuccess("admin_lokesh", "pixel_dev_1", disabledSnapshot())
        session1.onRemindLaterClicked(disabledSnapshot())

        // Simulate process restart with new controller reading same persisted store
        val session2 = AccessibilityPermissionReminderController(sharedBackingStore)
        val restartDisabled = session2.onForegroundResumed(disabledSnapshot())
        assertTrue(restartDisabled.pendingReminder)
        assertFalse(restartDisabled.shouldShowFlashCard)
        assertEquals(AccessibilityServiceOperationalState.DISABLED, restartDisabled.state)

        // Later restart / resume after user enables in Android Settings
        val restartEnabled = session2.onForegroundResumed(enabledOperationalSnapshot())
        assertFalse(restartEnabled.pendingReminder)
        assertFalse(restartEnabled.shouldShowFlashCard)
        assertEquals(AccessibilityServiceOperationalState.ENABLED, restartEnabled.state)
    }

    @Test
    fun scenario9_otherAccessibilityServicesEnabled_strictRecordsDisabled_stillTriggersReminder() {
        val otherEnabledServices = listOf(
            "com.google.android.marvin.talkback/com.google.android.marvin.talkback.TalkBackService",
            "com.samsung.accessibility/.assistantmenu.service.AssistantMenuService"
        ).joinToString(":")

        // Must never match unrelated package names even if ACCESSIBILITY_ENABLED = 1
        assertFalse(
            StrictAccessibilityServiceDetector.containsTargetComponent(
                otherEnabledServices,
                strictPkg,
                strictCls
            )
        )
        // Must match exact shorthand or full StrictRecords component only
        assertTrue(
            StrictAccessibilityServiceDetector.containsTargetComponent(
                "$otherEnabledServices:com.strictrecords.app/.StrictAccessibilityService",
                strictPkg,
                strictCls
            )
        )

        val snapshotWithOtherServicesOnly = StrictAccessibilityServiceDetector.classifyState(
            settingsReadOk = true,
            accessibilityEnabledSetting = 1,
            matchesInSettingsSecure = StrictAccessibilityServiceDetector.containsTargetComponent(
                otherEnabledServices,
                strictPkg,
                strictCls
            ),
            managerReadOk = true,
            matchesInAccessibilityManager = false,
            serviceOperational = false,
            targetComponentFlattened = strictComponent
        )
        assertEquals(AccessibilityServiceOperationalState.DISABLED, snapshotWithOtherServicesOnly.state)

        val controller = AccessibilityPermissionReminderController(InMemoryReminderStateStore())
        val decision = controller.onFirstAdminLoginSuccess("admin_lokesh", "pixel_dev_1", snapshotWithOtherServicesOnly)
        assertTrue(decision.shouldShowFlashCard)
        assertEquals(AccessibilityServiceOperationalState.DISABLED, decision.state)
    }

    @Test
    fun scenario10_persistedDeadlineSurvivesRemindLaterKillAndReboot_andRecordsRecovery() {
        val store = InMemoryReminderStateStore()
        val disabled = disabledSnapshot()
        val t0 = 1_700_000_000_000L

        val session1 = AccessibilityPermissionReminderController(store)
        val initial = session1.onFirstAdminLoginSuccess("admin_1", "a55", disabled, nowMs = t0)
        assertTrue(initial.shouldShowFlashCard)
        assertEquals(30, initial.countdownSecondsRemaining)

        // Remind Me Later dismisses flash card ONLY — countdown must remain active
        val dismissed = session1.onRemindLaterClicked(disabled, nowMs = t0 + 1_000L)
        assertFalse(dismissed.shouldShowFlashCard)
        assertTrue(dismissed.pendingReminder)

        val tickedWhileDismissed = session1.tickCountdownOneSecond(disabled, nowMs = t0 + 2_000L)
        assertEquals(28, tickedWhileDismissed.countdownSecondsRemaining)

        // Process kill / reboot 15 seconds later -> new controller instance computes remaining time from persisted deadline
        val session2 = AccessibilityPermissionReminderController(store)
        val afterKill = session2.currentDecision(disabled, nowMs = t0 + 15_000L)
        assertTrue(afterKill.pendingReminder)
        assertEquals(15, afterKill.countdownSecondsRemaining)
        assertFalse(afterKill.collapsedAfterExpiry)

        // Expired across kill/reboot -> collapses cleanly
        val afterExpiry = session2.currentDecision(disabled, nowMs = t0 + 35_000L)
        assertTrue(afterExpiry.collapsedAfterExpiry)
        assertEquals(0, afterExpiry.countdownSecondsRemaining)

        // Recovery clears pending reminder and records recovery timestamp
        val recovered = session2.onForegroundResumed(enabledOperationalSnapshot(), nowMs = t0 + 40_000L)
        assertFalse(recovered.pendingReminder)
        assertEquals(t0 + 40_000L, session2.getLastRecoveredAtMs())
    }
}
