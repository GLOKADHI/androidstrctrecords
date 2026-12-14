package com.strictrecords.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TwoAppHealthEvidenceCaptureTest {

    @Test
    fun testTwoAppRegistryOnlySupportsMiFitnessAndSweatcoin() {
        val allPackages = HealthAppRegistry.allSupportedPackages()
        assertTrue("com.xiaomi.wearable must be supported", allPackages.contains("com.xiaomi.wearable"))
        assertTrue("in.sweatco.app must be supported", allPackages.contains("in.sweatco.app"))

        // Unrelated apps must be rejected
        assertFalse("Google Fit must not be in allowlist", HealthAppRegistry.isSupported("com.google.android.apps.fitness"))
        assertFalse("WhatsApp must not be in allowlist", HealthAppRegistry.isSupported("com.whatsapp"))
        assertFalse("Instagram must not be in allowlist", HealthAppRegistry.isSupported("com.instagram.android"))
        assertFalse("Random package must not be in allowlist", HealthAppRegistry.isSupported("com.unrelated.randomapp"))

        assertNull("Non-supported package returns null", HealthAppRegistry.fromPackage("com.google.android.apps.fitness"))
    }

    @Test
    fun testMiFitnessPackageMapping() {
        val app1 = HealthAppRegistry.fromPackage("com.xiaomi.wearable")
        assertNotNull(app1)
        assertEquals(HealthAppRegistry.SupportedHealthApp.MI_FITNESS, app1)
        assertEquals("Mi Fitness", app1?.displayName)
        assertEquals("MIFITNESS_WORKFLOW_V1", app1?.workflowVersion)

        val appAlt = HealthAppRegistry.fromPackage("com.xiaomi.fit")
        assertNotNull(appAlt)
        assertEquals(HealthAppRegistry.SupportedHealthApp.MI_FITNESS, appAlt)
    }

    @Test
    fun testSweatcoinPackageMapping() {
        val app = HealthAppRegistry.fromPackage("in.sweatco.app")
        assertNotNull(app)
        assertEquals(HealthAppRegistry.SupportedHealthApp.SWEATCOIN, app)
        assertEquals("Sweatcoin", app?.displayName)
        assertEquals("SWEATCOIN_WORKFLOW_V1", app?.workflowVersion)
    }

    @Test
    fun testMiFitnessCategories() {
        val app = HealthAppRegistry.SupportedHealthApp.MI_FITNESS
        val keys = app.categories.map { it.key }

        assertEquals(8, keys.size)
        assertTrue(keys.contains("DAILY_OVERVIEW"))
        assertTrue(keys.contains("SLEEP_SUMMARY"))
        assertTrue(keys.contains("STEPS"))
        assertTrue(keys.contains("ACTIVE_CALORIES"))
        assertTrue(keys.contains("TOTAL_CALORIES"))
        assertTrue(keys.contains("HEART_RATE"))
        assertTrue(keys.contains("RESTING_HEART_RATE"))
        assertTrue(keys.contains("EXERCISE_HISTORY"))
    }

    @Test
    fun testSweatcoinCategories() {
        val app = HealthAppRegistry.SupportedHealthApp.SWEATCOIN
        val keys = app.categories.map { it.key }

        assertEquals(4, keys.size)
        assertTrue(keys.contains("DAILY_OVERVIEW"))
        assertTrue(keys.contains("VERIFIED_STEPS"))
        assertTrue(keys.contains("DAILY_EARNINGS"))
        assertTrue(keys.contains("ACTIVITY_HISTORY"))
    }

    @Test
    fun testHealthNavigationPolicyEnforcesReadOnlyBoundary() {
        // Prohibited actions on registered app must be blocked
        val editResult = HealthNavigationPolicy.validateAction(
            HealthNavigationPolicy.ReadOnlyActionType.OPEN_METRIC_DETAILS,
            "com.xiaomi.wearable",
            targetText = "Edit Profile"
        )
        assertFalse(editResult.isPermitted)
        assertTrue(editResult.reason.contains("BLOCKED"))

        val purchaseResult = HealthNavigationPolicy.validateAction(
            HealthNavigationPolicy.ReadOnlyActionType.OPEN_METRIC_DETAILS,
            "in.sweatco.app",
            targetText = "Claim Reward"
        )
        assertFalse(purchaseResult.isPermitted)
        assertTrue(purchaseResult.reason.contains("BLOCKED"))

        val deleteResult = HealthNavigationPolicy.validateAction(
            HealthNavigationPolicy.ReadOnlyActionType.OPEN_METRIC_DETAILS,
            "com.xiaomi.wearable",
            targetText = "Delete Activity"
        )
        assertFalse(deleteResult.isPermitted)

        // Read-only navigation on registered app must be permitted
        val sleepResult = HealthNavigationPolicy.validateAction(
            HealthNavigationPolicy.ReadOnlyActionType.OPEN_METRIC_DETAILS,
            "com.xiaomi.wearable",
            targetText = "Sleep"
        )
        assertTrue(sleepResult.isPermitted)

        val balanceResult = HealthNavigationPolicy.validateAction(
            HealthNavigationPolicy.ReadOnlyActionType.OPEN_READ_ONLY_DASHBOARD,
            "in.sweatco.app",
            targetText = "Balance"
        )
        assertTrue(balanceResult.isPermitted)
    }

    @Test
    fun testHealthNavigationPolicyRejectsUnregisteredApps() {
        val result = HealthNavigationPolicy.validateAction(
            HealthNavigationPolicy.ReadOnlyActionType.OPEN_READ_ONLY_TAB,
            "com.unregistered.app",
            targetText = "Health"
        )
        assertFalse(result.isPermitted)
        assertTrue(result.reason.contains("BLOCKED"))
    }

    @Test
    fun testAutomationEngineStateTransitions() {
        HealthCaptureAutomationEngine.stop()
        assertEquals(HealthCaptureAutomationEngine.EngineState.STOPPED, HealthCaptureAutomationEngine.currentState)

        HealthCaptureAutomationEngine.pause()
        // Cannot pause if stopped
        assertEquals(HealthCaptureAutomationEngine.EngineState.STOPPED, HealthCaptureAutomationEngine.currentState)
    }
}
