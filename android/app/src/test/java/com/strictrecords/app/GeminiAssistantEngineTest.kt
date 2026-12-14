package com.strictrecords.app

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/**
 * Pure JVM unit tests for the upgraded StrictRecords Interactive Gemini Assistant models & intent logic.
 */
class GeminiAssistantEngineTest {

    @Test
    fun classifyIntentCoversAll10CategoriesDurationAndAmbiguity() {
        assertEquals(
            GeminiHelpChatModels.IntentCategory.GYM_MODE_REQUEST,
            GeminiAssistantEngine.classifyIntent("I want to activate Gym Mode now.").category
        )
        val music = GeminiAssistantEngine.classifyIntent("Can I get permission to play music for 30 minutes?")
        assertEquals(GeminiHelpChatModels.IntentCategory.MUSIC_PLAYBACK_REQUEST, music.category)
        assertEquals(30, music.durationMinutes)

        assertEquals(
            GeminiHelpChatModels.IntentCategory.INSTAGRAM_UNLOCK_REQUEST,
            GeminiAssistantEngine.classifyIntent("Please unlock Instagram.").category
        )
        assertEquals(
            GeminiHelpChatModels.IntentCategory.YOUTUBE_UNLOCK_REQUEST,
            GeminiAssistantEngine.classifyIntent("Can I watch YouTube for 15 minutes?").category
        )
        assertEquals(
            GeminiHelpChatModels.IntentCategory.MARKETPLACE_PACKAGE_PURCHASE,
            GeminiAssistantEngine.classifyIntent("I have enough Coins. Buy a 15-minute YouTube package.").category
        )
        assertEquals(
            GeminiHelpChatModels.IntentCategory.TEMPORARY_PERMISSION_REQUEST,
            GeminiAssistantEngine.classifyIntent("I need Instagram for an urgent message.").category
        )
        assertEquals(
            GeminiHelpChatModels.IntentCategory.UNLOCK_STATUS_QUERY,
            GeminiAssistantEngine.classifyIntent("What happened to my Instagram request?").category
        )
        assertEquals(
            GeminiHelpChatModels.IntentCategory.ELIGIBILITY_QUERY,
            GeminiAssistantEngine.classifyIntent("Why is my YouTube still locked?").category
        )
        assertEquals(
            GeminiHelpChatModels.IntentCategory.POINTS_AND_COINS_QUERY,
            GeminiAssistantEngine.classifyIntent("How many Coins do I need?").category
        )
        assertEquals(
            GeminiHelpChatModels.IntentCategory.GENERAL_HELP,
            GeminiAssistantEngine.classifyIntent("Why was my morning proof rejected?").category
        )

        val unclear = GeminiAssistantEngine.classifyIntent("Please unlock an app")
        assertTrue(unclear.needsClarification)
        assertTrue(unclear.clarificationPrompt.isNotBlank())
    }

    @Test
    fun actionCardAndRequestRecordRoundTripJsonCleanly() {
        val card = GeminiHelpChatModels.ActionCardModel(
            cardType = "INSTAGRAM_ACCESS_PACKAGE",
            title = "INSTAGRAM ACCESS PACKAGE",
            target = "INSTAGRAM",
            statusBadge = "Eligible",
            approvalStatus = GeminiHelpChatModels.ActionStatus.PREVIEW,
            policyResult = "ELIGIBLE",
            requestId = "act_req_abc123",
            rows = listOf(
                GeminiHelpChatModels.ActionMetricRow("Duration", "15 minutes"),
                GeminiHelpChatModels.ActionMetricRow("Coin cost", "2 Coins"),
                GeminiHelpChatModels.ActionMetricRow("Available Coins", "5 Coins")
            ),
            actions = listOf(
                GeminiHelpChatModels.ActionButtonSpec(
                    actionId = "buy_mkt_instagram_15m",
                    actionType = "MARKETPLACE_PURCHASE",
                    label = "Buy Instagram Pass (15 Min) (2 Coins)",
                    style = "PRIMARY",
                    requiresConfirmation = true,
                    confirmationText = "You're requesting Instagram access for 15 minutes. Cost: 2 Coins. Balance after purchase: 3 Coins.",
                    payloadJson = JSONObject().put("product_id", "mkt_instagram_15m").toString()
                )
            )
        )
        val parsed = GeminiHelpChatModels.ActionCardModel.fromJson(card.toJson())
        assertNotNull(parsed)
        assertEquals("INSTAGRAM ACCESS PACKAGE", parsed!!.title)
        assertEquals(3, parsed.rows.size)
        assertEquals(1, parsed.actions.size)
        assertTrue(parsed.actions[0].requiresConfirmation)

        val req = GeminiHelpChatModels.AssistantRequestRecord(
            requestId = "act_req_abc123",
            userId = "user_lok",
            intentCategory = GeminiHelpChatModels.IntentCategory.MARKETPLACE_PACKAGE_PURCHASE,
            actionType = "MARKETPLACE_PURCHASE",
            requestedTarget = "INSTAGRAM",
            requestedDurationMinutes = 15,
            packageId = "mkt_instagram_15m",
            explanation = "Unlock Instagram",
            policyResult = "ELIGIBLE",
            approvalStatus = GeminiHelpChatModels.ActionStatus.PURCHASE_SUCCESSFUL,
            decisionReason = "Purchased Instagram Pass (15 Min)",
            idempotencyKey = "idem_1",
            transactionId = "coin_tx_123",
            purchaseId = "mkt_pur_123",
            createdAtMs = 1_700_000_000_000L,
            updatedAtMs = 1_700_000_000_000L,
            expiresAtMs = null
        )
        val parsedReq = GeminiHelpChatModels.AssistantRequestRecord.fromJson(req.toJson())
        assertNotNull(parsedReq)
        assertEquals("coin_tx_123", parsedReq!!.transactionId)
        assertEquals(GeminiHelpChatModels.ActionStatus.PURCHASE_SUCCESSFUL, parsedReq.approvalStatus)

        // Verify upgraded pipeline stage, pending sync status, and card sync metadata round-trip cleanly
        assertEquals(GeminiHelpChatModels.ActionStatus.PENDING_SYNC, GeminiHelpChatModels.ActionStatus.fromWire("PENDING_SYNC"))
        assertEquals(GeminiHelpChatModels.ProofPipelineStage.UPLOADING, GeminiHelpChatModels.ProofPipelineStage.fromWire("UPLOADING"))
        val gymCard = GeminiHelpChatModels.ActionCardModel(
            cardType = "GYM_MODE_REQUEST",
            title = "GYM MODE ACTIVATION",
            target = "GYM_MODE",
            statusBadge = "Activated",
            approvalStatus = GeminiHelpChatModels.ActionStatus.ACTIVATED,
            policyResult = "ACTIVATED",
            requestId = "gym_req_1",
            backendStatus = "ACTIVATED",
            windowsStatus = "PENDING_WINDOWS_SYNC",
            evidenceStatus = "VALIDATION_APPROVED",
            balanceTimestampMs = 1765000000000L
        )
        val decodedGym = GeminiHelpChatModels.ActionCardModel.fromJson(gymCard.toJson())
        assertNotNull(decodedGym)
        assertEquals("ACTIVATED", decodedGym!!.backendStatus)
        assertEquals("PENDING_WINDOWS_SYNC", decodedGym.windowsStatus)
        assertEquals("VALIDATION_APPROVED", decodedGym.evidenceStatus)
        assertEquals(1765000000000L, decodedGym.balanceTimestampMs)
    }

    @Test
    fun healthComponentFreshnessCheckWorks() {
        val now = System.currentTimeMillis()
        val fresh = GeminiHelpChatModels.ServiceComponentHealth(
            key = "shared_backend", label = "Shared Backend", status = "ONLINE",
            online = true, checkedAtMs = now, freshnessTtlMs = 35_000L
        )
        val stale = fresh.copy(checkedAtMs = now - 60_000L)
        assertTrue(fresh.isFresh(now))
        assertFalse(stale.isFresh(now))
    }

    @Test
    fun coinWalletBalanceCheckMatchesBalancedConversionRule() {
        val w = CoinsMarketplaceManager.CoinWallet.calculate(
            currentEligiblePointsBalance = 460,
            conversionThresholdPoints = 150,
            lifetimeCoinsSpent = 2
        )
        assertEquals(3, w.eligibleCoinEntitlement)
        assertEquals(1, w.availableCoins)
        assertEquals(0, w.coinDebt)
        assertEquals(140, w.pointsToNextCoin)
    }

    @Test
    fun onDeviceGemmaAssistantPromptGroundsStrictRecordsRulesAndHistory() {
        val payload = JSONObject()
            .put("message", "How do Coins work?")
            .put("context", JSONObject().put("verified_points", 320).put("available_coins", 2))
            .put("history", JSONArray().put(JSONObject().put("role", "user").put("content", "Hi")))
        val prompt = OnDeviceAiFallback.buildAssistantChatPrompt(payload)
        assertTrue(prompt.contains("150 earned points"))
        assertTrue(prompt.contains("CURRENT_APP_CONTEXT_JSON"))
        assertTrue(prompt.contains("\"available_coins\":2"))
        assertTrue(prompt.contains("RECENT_CHAT_TURNS"))
        assertTrue(prompt.contains("USER_REQUEST: How do Coins work?"))
    }

    @Test
    fun classifyIntentCoversPrivilegedBookingsBathScheduleAndProofClaims() {
        assertEquals(
            GeminiHelpChatModels.IntentCategory.EXAM_BOOKING_REQUEST,
            GeminiAssistantEngine.classifyIntent("Book my exam slot tomorrow from 9 AM to 11 AM.").category
        )
        assertEquals(
            GeminiHelpChatModels.IntentCategory.TRAVEL_BOOKING_REQUEST,
            GeminiAssistantEngine.classifyIntent("I booked a train tomorrow. Here is my ticket.").category
        )
        assertEquals(
            GeminiHelpChatModels.IntentCategory.MOVIE_BOOKING_REQUEST,
            GeminiAssistantEngine.classifyIntent("I booked a movie for 7:30 PM. Adjust my schedule.").category
        )
        assertEquals(
            GeminiHelpChatModels.IntentCategory.BATH_TIMING_CHANGE_REQUEST,
            GeminiAssistantEngine.classifyIntent("Move Bath 1 to 6:30 AM.").category
        )
        assertEquals(
            GeminiHelpChatModels.IntentCategory.DAILY_SCHEDULE_CHANGE_REQUEST,
            GeminiAssistantEngine.classifyIntent("Move my study session to 6 PM because I have an appointment.").category
        )
        assertEquals(
            GeminiHelpChatModels.IntentCategory.PROOF_VALIDATION_AND_CLAIM_REQUEST,
            GeminiAssistantEngine.classifyIntent("Validate my college attendance proof and claim my points.").category
        )
        assertEquals(
            GeminiHelpChatModels.IntentCategory.POINTS_AND_COINS_QUERY,
            GeminiAssistantEngine.classifyIntent("Why did I lose points?").category
        )
        assertEquals(
            GeminiHelpChatModels.IntentCategory.TEMPORARY_PERMISSION_REQUEST,
            GeminiAssistantEngine.classifyIntent("Unlock Instagram for 10 minutes. I need to respond to an important college message.").category
        )
    }
}
