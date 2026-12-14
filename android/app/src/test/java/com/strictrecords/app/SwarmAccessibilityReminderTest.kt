package com.strictrecords.app

import android.content.Context
import android.content.ContextWrapper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SwarmAccessibilityReminderTest {

    private lateinit var mockContext: Context
    private lateinit var graceStore: AccessibilityGraceManager.InMemoryGraceStore
    private lateinit var reminderStore: InMemoryReminderStore
    private lateinit var testClock: TestClock
    private lateinit var serviceChecker: TestServiceChecker
    private lateinit var ledgerWriter: TestLedgerWriter
    private lateinit var alarmScheduler: TestAlarmScheduler
    private lateinit var notificationPoster: TestNotificationPoster
    private lateinit var overlayController: FakeOverlayController
    private lateinit var envAdapter: FakeEnvironmentAdapter

    private val strictPkg = "com.strictrecords.app"
    private val strictCls = "com.strictrecords.app.StrictAccessibilityService"
    private val strictComponent = "$strictPkg/$strictCls"

    class InMemoryReminderStore : AccessibilityReminderStateStore {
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

    class TestClock(var wallMs: Long = 1_700_000_000_000L, var elapsedMs: Long = 100_000L) : AccessibilityGraceManager.Clock {
        override fun currentTimeMillis(): Long = wallMs
        override fun elapsedRealtime(): Long = elapsedMs

        fun advance(millis: Long) {
            wallMs += millis
            elapsedMs += millis
        }
    }

    class TestServiceChecker : AccessibilityGraceManager.ServiceStatusChecker {
        var stateKnown: Boolean = true
        var enabledInSettings: Boolean = true
        var serviceConnected: Boolean = true
        var usageGranted: Boolean = true
        var financialPause: Boolean = false

        override fun isAccessibilityStateKnown(context: Context): Boolean = stateKnown
        override fun isAccessibilityServiceEnabled(context: Context): Boolean = enabledInSettings
        override fun isServiceConnected(): Boolean = serviceConnected
        override fun hasUsageStatsPermission(context: Context): Boolean = usageGranted
        override fun isFinancialPauseActive(context: Context): Boolean = financialPause
    }

    class TestLedgerWriter : AccessibilityGraceManager.LedgerWriter {
        val penaltyTxIds = mutableListOf<String>()
        var score: Int = 100

        override fun recordPenalty(
            context: Context,
            date: String,
            episodeId: String,
            minuteIndex: Int,
            packageName: String,
            intervalStartMs: Long,
            intervalEndMs: Long,
            confirmedDurationMs: Long,
            points: Int
        ): Boolean {
            val txId = "tx_acc_${episodeId}_m$minuteIndex"
            if (penaltyTxIds.contains(txId)) return false
            penaltyTxIds.add(txId)
            score += points
            return true
        }

        override fun hasScoreEvent(context: Context, eventId: String): Boolean = penaltyTxIds.contains(eventId)
        override fun getScore(context: Context, date: String): Int = score
        override fun currentDate(context: Context): String = "2026-12-11"
    }

    class TestAlarmScheduler : AccessibilityGraceManager.AlarmScheduler {
        val scheduled = mutableListOf<Pair<Long, String>>()
        var cancelCount: Int = 0

        override fun scheduleAlarm(context: Context, triggerAtWallMs: Long, episodeId: String) {
            scheduled.add(triggerAtWallMs to episodeId)
        }

        override fun cancelAlarm(context: Context) {
            cancelCount++
        }
    }

    class TestNotificationPoster : AccessibilityGraceManager.NotificationPoster {
        var postCount: Int = 0
        var cancelCount: Int = 0
        var lastEpisodeId: String = ""
        var lastRemainingMs: Long = -1L
        var lastMissingType: String = ""

        override fun postInterruptionNotification(
            context: Context,
            episodeId: String,
            remainingMs: Long,
            deadlineWallMs: Long,
            missingAccessType: String,
            totalPenalty: Int,
            overdueSeconds: Long
        ) {
            postCount++
            lastEpisodeId = episodeId
            lastRemainingMs = remainingMs
            lastMissingType = missingAccessType
        }

        override fun cancelInterruptionNotification(context: Context) {
            cancelCount++
        }
    }

    class FakeOverlayController : AccessibilityLifecycleCoordinator.OverlayController {
        var showCalls: Int = 0
        var hideAllCalls: Int = 0
        var dismissFlashCalls: Int = 0
        var returnedForegroundCalls: Int = 0
        var isOverlayShowing: Boolean = false
        var lastRemainingMs: Long = -1L

        override fun showCountdownOverlay(context: Context, remainingMs: Long) {
            showCalls++
            isOverlayShowing = true
            lastRemainingMs = remainingMs
        }

        override fun hideAllOverlays() {
            hideAllCalls++
            isOverlayShowing = false
        }

        override fun dismissInAppFlashCard() {
            dismissFlashCalls++
        }

        override fun onReturnedToForeground(context: Context) {
            returnedForegroundCalls++
            isOverlayShowing = false
        }
    }

    class FakeEnvironmentAdapter : AccessibilityLifecycleCoordinator.EnvironmentAdapter {
        var overlayGranted: Boolean = true
        var notificationsGranted: Boolean = true
        var batteryExempt: Boolean = true

        override fun canDrawOverlays(context: Context): Boolean = overlayGranted
        override fun canPostNotifications(context: Context): Boolean = notificationsGranted
        override fun isIgnoringBatteryOptimizations(context: Context): Boolean = batteryExempt
    }

    private fun currentSnapshotFromChecker(): AccessibilityDetectionSnapshot {
        return when {
            !serviceChecker.stateKnown -> StrictAccessibilityServiceDetector.classifyState(
                settingsReadOk = false,
                accessibilityEnabledSetting = null,
                matchesInSettingsSecure = false,
                managerReadOk = false,
                matchesInAccessibilityManager = false,
                serviceOperational = serviceChecker.serviceConnected,
                targetComponentFlattened = strictComponent,
                errorMessage = "SecurityException"
            )
            serviceChecker.enabledInSettings -> StrictAccessibilityServiceDetector.classifyState(
                settingsReadOk = true,
                accessibilityEnabledSetting = 1,
                matchesInSettingsSecure = true,
                managerReadOk = true,
                matchesInAccessibilityManager = true,
                serviceOperational = serviceChecker.serviceConnected,
                targetComponentFlattened = strictComponent
            )
            else -> StrictAccessibilityServiceDetector.classifyState(
                settingsReadOk = true,
                accessibilityEnabledSetting = 0,
                matchesInSettingsSecure = false,
                managerReadOk = true,
                matchesInAccessibilityManager = false,
                serviceOperational = false,
                targetComponentFlattened = strictComponent
            )
        }
    }

    @Before
    fun setUp() {
        mockContext = object : ContextWrapper(null) {
            override fun getPackageName(): String = strictPkg
            override fun getApplicationContext(): Context = this
        }
        graceStore = AccessibilityGraceManager.InMemoryGraceStore()
        reminderStore = InMemoryReminderStore()
        testClock = TestClock()
        serviceChecker = TestServiceChecker()
        ledgerWriter = TestLedgerWriter()
        alarmScheduler = TestAlarmScheduler()
        notificationPoster = TestNotificationPoster()
        overlayController = FakeOverlayController()
        envAdapter = FakeEnvironmentAdapter()

        AccessibilityGraceManager.setStoreForTesting(graceStore)
        AccessibilityGraceManager.setClockForTesting(testClock)
        AccessibilityGraceManager.setServiceStatusCheckerForTesting(serviceChecker)
        AccessibilityGraceManager.setLedgerWriterForTesting(ledgerWriter)
        AccessibilityGraceManager.setUsageEventsProviderForTesting(
            object : AccessibilityGraceManager.UsageEventsProvider {
                override fun queryEvents(context: Context, startMs: Long, endMs: Long) = emptyList<AccessibilityGraceManager.UsageEventModel>()
            }
        )
        AccessibilityGraceManager.setAlarmSchedulerForTesting(alarmScheduler)
        AccessibilityGraceManager.setNotificationPosterForTesting(notificationPoster)
        AccessibilityGraceManager.setSessionSuspensionCheckerForTesting { false }
        AccessibilityGraceManager.setSelectedPackagesForTesting(setOf("com.google.android.youtube"))

        AccessibilityPermissionReminderManager.setStoreForTesting(reminderStore)
        AccessibilityPermissionReminderManager.setInspectorForTesting { currentSnapshotFromChecker() }

        AccessibilityLifecycleCoordinator.setOverlayControllerForTesting(overlayController)
        AccessibilityLifecycleCoordinator.setEnvironmentAdapterForTesting(envAdapter)
    }

    @After
    fun tearDown() {
        AccessibilityGraceManager.resetForTesting()
        AccessibilityPermissionReminderManager.resetForTesting()
        AccessibilityLifecycleCoordinator.resetForTesting()
    }

    @Test
    fun stateParsing_distinguishesExactComponent_masterToggleOff_andReadFailures() {
        // 1. Exact shorthand & full class name matching, ignoring unrelated services
        val enabledServices = "com.google.android.marvin.talkback/.TalkBackService:$strictPkg/.StrictAccessibilityService"
        assertTrue(StrictAccessibilityServiceDetector.containsTargetComponent(enabledServices, strictPkg, strictCls))
        assertFalse(
            StrictAccessibilityServiceDetector.containsTargetComponent(
                "com.google.android.marvin.talkback/.TalkBackService",
                strictPkg,
                strictCls
            )
        )

        // 2. Master ACCESSIBILITY_ENABLED == 0 must classify as DISABLED even if manager list is stale
        val masterOff = StrictAccessibilityServiceDetector.classifyState(
            settingsReadOk = true,
            accessibilityEnabledSetting = 0,
            matchesInSettingsSecure = true,
            managerReadOk = true,
            matchesInAccessibilityManager = true,
            serviceOperational = false,
            targetComponentFlattened = strictComponent
        )
        assertEquals(AccessibilityServiceOperationalState.DISABLED, masterOff.state)

        // 3. Enabled in Settings + AccessibilityManager, binder not yet bound -> ENABLED_BUT_NOT_OPERATIONAL
        val binderRestart = StrictAccessibilityServiceDetector.classifyState(
            settingsReadOk = true,
            accessibilityEnabledSetting = 1,
            matchesInSettingsSecure = true,
            managerReadOk = true,
            matchesInAccessibilityManager = true,
            serviceOperational = false,
            targetComponentFlattened = strictComponent
        )
        assertEquals(AccessibilityServiceOperationalState.ENABLED_BUT_NOT_OPERATIONAL, binderRestart.state)

        // 4. Settings.Secure read threw/lagged while service not bound -> UNKNOWN (never false DISABLED)
        val settingsLag = StrictAccessibilityServiceDetector.classifyState(
            settingsReadOk = false,
            accessibilityEnabledSetting = null,
            matchesInSettingsSecure = false,
            managerReadOk = true,
            matchesInAccessibilityManager = false,
            serviceOperational = false,
            targetComponentFlattened = strictComponent,
            errorMessage = "SecurityException"
        )
        assertEquals(AccessibilityServiceOperationalState.UNKNOWN, settingsLag.state)
    }

    @Test
    fun transientUnavailabilityAndReadLag_neverTriggerFalsePointDeductionsOrResets() {
        // 1. Binder restart / process restart: enabled in Settings, not yet connected
        serviceChecker.enabledInSettings = true
        serviceChecker.serviceConnected = false
        serviceChecker.stateKnown = true

        val s1 = AccessibilityGraceManager.checkAccessibilityState(mockContext)
        assertFalse(s1.isInterrupted)
        assertEquals(AccessibilityGraceManager.STATE_MONITORING_STATUS_UNKNOWN, s1.stateCode)

        // Even 10 minutes later while enabled in Settings (e.g. OEM delayed rebind), zero penalty deductions!
        testClock.advance(600_000L)
        val s2 = AccessibilityGraceManager.checkAccessibilityState(mockContext)
        val reconTransient = AccessibilityGraceManager.reconcileInterruption(mockContext)
        assertFalse(s2.isInterrupted)
        assertEquals(0, reconTransient.totalDeductedPoints)
        assertEquals(0, ledgerWriter.penaltyTxIds.size)
        assertEquals(100, ledgerWriter.score)
        assertEquals(0, alarmScheduler.scheduled.size)
        assertEquals(0, notificationPoster.postCount)

        // 2. Settings.Secure read throws/lags (stateKnown = false): zero false interruption or point reset
        serviceChecker.stateKnown = false
        serviceChecker.enabledInSettings = false
        val unknownStatus = AccessibilityGraceManager.checkAccessibilityState(mockContext)
        val reconUnknown = AccessibilityGraceManager.reconcileInterruption(mockContext)
        assertFalse(unknownStatus.isInterrupted)
        assertEquals(0, reconUnknown.newDeductionsCount)
        assertEquals(100, ledgerWriter.score)

        // 3. Enabled in Settings + binder unbound + Usage Access missing: blames ONLY Usage Access, not Accessibility
        serviceChecker.stateKnown = true
        serviceChecker.enabledInSettings = true
        serviceChecker.serviceConnected = false
        serviceChecker.usageGranted = false
        val usageOnly = AccessibilityGraceManager.checkAccessibilityState(mockContext)
        assertTrue(usageOnly.isInterrupted)
        assertEquals(AccessibilityGraceManager.MISSING_TYPE_USAGE_ACCESS, usageOnly.missingAccessType)
    }

    @Test
    fun confirmedDisabledState_persistsCountdownAcrossRestart_andDeductsAfterGraceExpiry() {
        serviceChecker.enabledInSettings = false
        serviceChecker.serviceConnected = false
        val t0 = testClock.wallMs

        val startState = AccessibilityLifecycleCoordinator.onAppStart(mockContext)
        assertFalse(startState.isRestored)
        assertTrue(startState.graceStatus.isInterrupted)
        val episodeId = startState.graceStatus.episodeId
        assertTrue(episodeId.isNotBlank())
        assertEquals(t0 + AccessibilityGraceManager.GRACE_DURATION_MS, startState.graceStatus.graceDeadlineWallMs)
        assertEquals(1, notificationPoster.postCount)

        // Advance 2m 30s and simulate process restart (new store wrapper reading same persisted store)
        testClock.advance(150_000L)
        val afterRestart = AccessibilityLifecycleCoordinator.onAppResumeRecheck(mockContext)
        assertEquals(episodeId, afterRestart.graceStatus.episodeId)
        assertEquals(150_000L, afterRestart.graceStatus.remainingGraceMs)
        assertEquals(t0 + AccessibilityGraceManager.GRACE_DURATION_MS, afterRestart.graceStatus.graceDeadlineWallMs)
        assertEquals(100, ledgerWriter.score)

        // Advance past 5m grace to 7m total elapsed -> 2 overdue minutes = -2 points (idempotent)
        testClock.advance(270_000L)
        val recon1 = AccessibilityGraceManager.reconcileInterruption(mockContext)
        val recon2 = AccessibilityGraceManager.reconcileInterruption(mockContext)
        assertEquals(2, recon1.totalDeductedPoints)
        assertEquals(0, recon2.newDeductionsCount)
        assertEquals(98, ledgerWriter.score)
        assertEquals(2, ledgerWriter.penaltyTxIds.size)
    }

    @Test
    fun missingOverlayPermission_neverAttemptsOverlayAndExposesClearInstructions() {
        serviceChecker.enabledInSettings = false
        serviceChecker.serviceConnected = false
        envAdapter.overlayGranted = false
        envAdapter.notificationsGranted = false
        envAdapter.batteryExempt = false

        val bgState = AccessibilityLifecycleCoordinator.onAppBackgrounded(mockContext)
        assertTrue(bgState.graceStatus.isInterrupted)
        assertFalse(bgState.shouldShowFloatingCountdown)
        assertEquals(0, overlayController.showCalls)
        assertFalse(bgState.permissions.canDrawOverlays)
        assertFalse(bgState.permissions.canPostNotifications)
        assertFalse(bgState.permissions.isIgnoringBatteryOptimizations)
        assertTrue(bgState.permissions.overlayInstructions.size >= 3)
        assertTrue(bgState.permissions.notificationInstructions.isNotEmpty())
        assertTrue(bgState.permissions.batteryInstructions.isNotEmpty())

        // Grant overlay permission -> backgrounding now shows singleton countdown overlay
        envAdapter.overlayGranted = true
        val bgWithOverlay = AccessibilityLifecycleCoordinator.onAppBackgrounded(mockContext)
        assertTrue(bgWithOverlay.shouldShowFloatingCountdown)
        assertEquals(1, overlayController.showCalls)
        assertTrue(overlayController.isOverlayShowing)

        // Repeated checks keep a single episode and single onset notification
        val prevEpisode = bgWithOverlay.graceStatus.episodeId
        val checkAgain = AccessibilityGraceManager.checkAccessibilityState(mockContext)
        assertEquals(prevEpisode, checkAgain.episodeId)
        assertEquals(1, notificationPoster.postCount)
    }

    @Test
    fun immediateCancellationUponRestoration_viaServiceConnectAndResumeRecheck() {
        // Start confirmed interruption + active reminder flash state + floating overlay
        serviceChecker.enabledInSettings = false
        serviceChecker.serviceConnected = false
        AccessibilityPermissionReminderManager.onFirstAdminLoginSuccess(mockContext, "admin1", "dev1")
        AccessibilityLifecycleCoordinator.onAppBackgrounded(mockContext)
        assertTrue(overlayController.isOverlayShowing)
        assertEquals(1, notificationPoster.postCount)

        // Case A: Immediate cleanup when StrictAccessibilityService.onServiceConnected() fires
        serviceChecker.enabledInSettings = true
        serviceChecker.serviceConnected = true
        val connectedState = AccessibilityLifecycleCoordinator.onAccessibilityServiceConnected(mockContext)
        assertTrue(connectedState.isRestored)
        assertFalse(connectedState.graceStatus.isInterrupted)
        assertFalse(connectedState.reminderDecision.pendingReminder)
        assertFalse(overlayController.isOverlayShowing)
        assertTrue(overlayController.hideAllCalls >= 1)
        assertTrue(alarmScheduler.cancelCount >= 1)
        assertTrue(notificationPoster.cancelCount >= 1)

        // Case B: New interruption, then user restores in Settings and returns to app -> onAppResumeRecheck clears everything
        serviceChecker.enabledInSettings = false
        serviceChecker.serviceConnected = false
        val ep2 = AccessibilityLifecycleCoordinator.onAppBackgrounded(mockContext)
        assertTrue(ep2.graceStatus.isInterrupted)
        assertNotEquals(connectedState.graceStatus.episodeId, ep2.graceStatus.episodeId)

        val hidesBeforeResume = overlayController.hideAllCalls
        val cancelsBeforeResume = notificationPoster.cancelCount
        serviceChecker.enabledInSettings = true
        serviceChecker.serviceConnected = true

        val resumedState = AccessibilityLifecycleCoordinator.onAppResumeRecheck(mockContext)
        assertTrue(resumedState.isRestored)
        assertFalse(resumedState.graceStatus.isInterrupted)
        assertFalse(overlayController.isOverlayShowing)
        assertTrue(overlayController.hideAllCalls > hidesBeforeResume)
        assertTrue(notificationPoster.cancelCount > cancelsBeforeResume)
    }
}
