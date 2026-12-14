package com.strictrecords.app

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class HealthNavigationStateMachineTest {

    @Test
    fun testTwoAppRegistryValidation() {
        // Mi Fitness packages
        assertTrue(HealthNavigationPolicy.RegisteredHealthApp.isRegistered("com.xiaomi.wearable"))
        assertTrue(HealthNavigationPolicy.RegisteredHealthApp.isRegistered("com.xiaomi.fit"))
        assertTrue(HealthNavigationPolicy.RegisteredHealthApp.isRegistered("com.mi.health"))
        assertEquals(
            HealthNavigationPolicy.RegisteredHealthApp.MI_FITNESS,
            HealthNavigationPolicy.RegisteredHealthApp.fromPackage("com.xiaomi.wearable")
        )

        // Sweatcoin package
        assertTrue(HealthNavigationPolicy.RegisteredHealthApp.isRegistered("in.sweatco.app"))
        assertEquals(
            HealthNavigationPolicy.RegisteredHealthApp.SWEATCOIN,
            HealthNavigationPolicy.RegisteredHealthApp.fromPackage("in.sweatco.app")
        )

        // Unregistered third-party packages must be rejected
        assertFalse(HealthNavigationPolicy.RegisteredHealthApp.isRegistered("com.google.android.apps.fitness"))
        assertFalse(HealthNavigationPolicy.RegisteredHealthApp.isRegistered("com.android.chrome"))
        assertFalse(HealthNavigationPolicy.RegisteredHealthApp.isRegistered("com.instagram.android"))
        assertNull(HealthNavigationPolicy.RegisteredHealthApp.fromPackage("com.whatsapp"))
    }

    @Test
    fun testReadOnlyActionAllowlist() {
        // Read-only actions must be permitted for registered apps on safe targets
        val allowedTargets = listOf(
            "Health", "Sleep", "Heart rate", "Blood pressure",
            "Blood oxygen", "Weight", "Stress", "Vitality score",
            "Balance", "Transactions", "Today", "View all transactions"
        )

        for (target in allowedTargets) {
            val resMi = HealthNavigationPolicy.validateAction(
                actionType = HealthNavigationPolicy.ReadOnlyActionType.OPEN_METRIC_DETAILS,
                foregroundPackage = "com.xiaomi.wearable",
                targetText = target
            )
            assertTrue("Expected '$target' to be permitted in Mi Fitness, but got: ${resMi.reason}", resMi.isPermitted)

            val resSweat = HealthNavigationPolicy.validateAction(
                actionType = HealthNavigationPolicy.ReadOnlyActionType.OPEN_READ_ONLY_DASHBOARD,
                foregroundPackage = "in.sweatco.app",
                targetText = target
            )
            assertTrue("Expected '$target' to be permitted in Sweatcoin, but got: ${resSweat.reason}", resSweat.isPermitted)
        }
    }

    @Test
    fun testStrictReadOnlyPolicyBlocksProhibitedOperations() {
        // All modifying, purchasing, claiming, editing, or setting operations must be blocked
        val prohibitedActions = listOf(
            "Edit profile", "Delete activity", "Claim reward", "Purchase",
            "Buy now", "Spend Sweatcoins", "Redeem 500 coins", "Activate offer",
            "Account settings", "Change goal", "Clear history", "Subscribe for $4.99",
            "Try for $1", "Get started"
        )

        for (target in prohibitedActions) {
            val res = HealthNavigationPolicy.validateAction(
                actionType = HealthNavigationPolicy.ReadOnlyActionType.OPEN_METRIC_DETAILS,
                foregroundPackage = "in.sweatco.app",
                targetText = target
            )
            assertFalse("Expected '$target' to be BLOCKED, but was permitted!", res.isPermitted)
            assertTrue(res.reason.startsWith("BLOCKED"))
        }

        // Must reject actions when foreground package is not registered
        val unregisteredRes = HealthNavigationPolicy.validateAction(
            actionType = HealthNavigationPolicy.ReadOnlyActionType.OPEN_READ_ONLY_TAB,
            foregroundPackage = "com.random.unregistered.app",
            targetText = "Health"
        )
        assertFalse(unregisteredRes.isPermitted)
        assertTrue(unregisteredRes.reason.contains("not among registered apps"))
    }

    @Test
    fun testGemmaRecoveryResponseParsing() {
        val jsonString = """
        {
          "application": "MI_FITNESS",
          "current_page": "ERROR_PAGE",
          "expected_page": "Blood pressure",
          "page_match": false,
          "visible_sections": ["components.exceptionView.runtimeError", "Back"],
          "loading_state": "ERROR",
          "recommended_action": {
            "type": "BACK",
            "target_description": "Back",
            "direction": null
          },
          "expected_result": "Return to Health dashboard",
          "confidence": "HIGH",
          "requires_user_action": false,
          "reason": "Detected runtime error screen"
        }
        """.trimIndent()

        val json = JSONObject(jsonString)
        val decision = GemmaVisualRecoveryManager.parseDecisionJson(json)

        assertEquals("MI_FITNESS", decision.application)
        assertEquals("ERROR_PAGE", decision.currentPage)
        assertEquals("Blood pressure", decision.expectedPage)
        assertEquals("ERROR", decision.loadingState)
        assertEquals("BACK", decision.recommendedAction.type)
        assertEquals("Back", decision.recommendedAction.targetDescription)
        assertEquals("HIGH", decision.confidence)
        assertFalse(decision.requiresUserAction)

        val validation = GemmaVisualRecoveryManager.validateRecommendation(decision, "com.xiaomi.wearable")
        assertTrue(validation.isPermitted)
    }

    @Test
    fun testGemmaRecoveryRejectsProhibitedRecommendation() {
        val maliciousJson = """
        {
          "application": "SWEATCOIN",
          "current_page": "HOME",
          "expected_page": "Balance",
          "page_match": false,
          "visible_sections": ["Daily rewards", "Claim"],
          "loading_state": "STABLE",
          "recommended_action": {
            "type": "TAP",
            "target_description": "Claim 5 Sweatcoins",
            "direction": null
          },
          "expected_result": "Claim reward",
          "confidence": "HIGH",
          "requires_user_action": false,
          "reason": "Claim button visible"
        }
        """.trimIndent()

        val json = JSONObject(maliciousJson)
        val decision = GemmaVisualRecoveryManager.parseDecisionJson(json)
        assertEquals("TAP", decision.recommendedAction.type)

        // HealthNavigationPolicy MUST reject this recommendation even though Gemma recommended it!
        val validation = GemmaVisualRecoveryManager.validateRecommendation(decision, "in.sweatco.app")
        assertFalse("Gemma recommendation to claim rewards must be rejected by policy!", validation.isPermitted)
        assertTrue(validation.reason.contains("BLOCKED"))
    }

    @Test
    fun testGemmaRecoveryHeuristicsFallback() {
        // Test Error state heuristic
        val errDecision = GemmaVisualRecoveryManager.buildHeuristicDecision(
            app = HealthNavigationPolicy.RegisteredHealthApp.MI_FITNESS,
            expectedStep = "OPEN_BLOOD_PRESSURE",
            expectedPage = "Blood pressure",
            visibleTexts = listOf("components.exceptionView.runtimeError", "Back"),
            errorMessage = "runtimeError"
        )
        assertEquals("BACK", errDecision.recommendedAction.type)
        assertEquals("ERROR", errDecision.loadingState)
        assertEquals("HIGH", errDecision.confidence)

        // Test Loading / Minting state heuristic
        val loadDecision = GemmaVisualRecoveryManager.buildHeuristicDecision(
            app = HealthNavigationPolicy.RegisteredHealthApp.SWEATCOIN,
            expectedStep = "OPEN_BALANCE_PAGE",
            expectedPage = "Balance",
            visibleTexts = listOf("Minting coins", "Please wait"),
            errorMessage = null
        )
        assertEquals("WAIT", loadDecision.recommendedAction.type)
        assertEquals("LOADING", loadDecision.loadingState)
        assertEquals("HIGH", loadDecision.confidence)

        // Test Unknown page heuristic
        val unknownDecision = GemmaVisualRecoveryManager.buildHeuristicDecision(
            app = HealthNavigationPolicy.RegisteredHealthApp.SWEATCOIN,
            expectedStep = "HOME_VERIFIED",
            expectedPage = "Home",
            visibleTexts = listOf("Completely unknown screen layout"),
            errorMessage = "Control not found"
        )
        assertEquals("ASK_USER", unknownDecision.recommendedAction.type)
        assertEquals("LOW", unknownDecision.confidence)
        assertTrue(unknownDecision.requiresUserAction)
    }

    @Test
    fun testStateMachinesWorkflowConstants() {
        assertEquals("MIFITNESS_DEFAULT_NAV_V1", HealthEvidenceNavigationStateMachine.PROFILE_MIFITNESS)
        assertEquals("SWEATCOIN_DEFAULT_NAV_V1", HealthEvidenceNavigationStateMachine.PROFILE_SWEATCOIN)

        // Verify Mi Fitness sequence includes BP crash recovery and stress
        val miSteps = HealthEvidenceNavigationStateMachine.MiFitnessStep.values().map { it.name }
        assertTrue(miSteps.contains("HEALTH_TAB_VERIFIED"))
        assertTrue(miSteps.contains("CAPTURE_HEALTH_OVERVIEW"))
        assertTrue(miSteps.contains("SCROLL_HEALTH_DASHBOARD"))
        assertTrue(miSteps.contains("CAPTURE_LOWER_METRICS"))
        assertTrue(miSteps.contains("OPEN_SLEEP_IF_AVAILABLE"))
        assertTrue(miSteps.contains("CAPTURE_SLEEP_RESULT"))
        assertTrue(miSteps.contains("OPEN_BLOOD_PRESSURE_IF_AVAILABLE"))
        assertTrue(miSteps.contains("CAPTURE_OR_RECORD_UNAVAILABLE_BP"))
        assertTrue(miSteps.contains("OPEN_STRESS_IF_AVAILABLE"))
        assertTrue(miSteps.contains("CAPTURE_STRESS_RESULT"))
        assertTrue(miSteps.contains("MIFITNESS_COLLECTION_COMPLETE"))

        // Verify Sweatcoin sequence includes minting wait and balance
        val sweatSteps = HealthEvidenceNavigationStateMachine.SweatcoinStep.values().map { it.name }
        assertTrue(sweatSteps.contains("HOME_VERIFIED"))
        assertTrue(sweatSteps.contains("CAPTURE_MY_STATS"))
        assertTrue(sweatSteps.contains("LOCATE_ACCOUNT_BALANCE"))
        assertTrue(sweatSteps.contains("WAIT_FOR_MINTING"))
        assertTrue(sweatSteps.contains("CAPTURE_BALANCE"))
        assertTrue(sweatSteps.contains("CAPTURE_TODAY_TRANSACTIONS"))
        assertTrue(sweatSteps.contains("SWEATCOIN_COLLECTION_COMPLETE"))
    }
}
