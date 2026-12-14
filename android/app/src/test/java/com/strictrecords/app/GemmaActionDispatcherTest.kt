package com.strictrecords.app

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class GemmaActionDispatcherTest {

    private fun sampleChatContext(): GeminiHelpChatModels.ContextReferencePayload {
        return GeminiHelpChatModels.ContextReferencePayload(
            screenContext = GeminiHelpChatModels.ScreenContext.HOME,
            userId = "u_gemma_test",
            deviceId = "dev_a55_test",
            currentDate = "2026-12-09",
            screenSummaryJson = JSONObject().apply {
                put("current_time_ist", "2026-12-09 10:15")
                put("current_hour_ist", 10)
                put("points_balance", 150)
                put("available_coins", 12)
                put("backend_online", true)
                put("windows_online", false)
                put("gemma_online", true)
            },
            suggestedPrompts = listOf("Mark this hour as travel")
        )
    }

    @Test
    fun contextPayloadAndPromptExposeToolRegistryInsteadOfReadOnlyConstraint() {
        val chatContext = sampleChatContext()
        val backendJson = chatContext.toBackendJson()
        assertFalse(backendJson.has("assistant_constraints"))
        val caps = backendJson.getJSONObject("assistant_capabilities")
        assertTrue(caps.optBoolean("tool_calling_enabled"))
        assertTrue(caps.optBoolean("travel_slot_change"))
        assertTrue(caps.optBoolean("schedule_management"))
        assertTrue(caps.optBoolean("temp_unlocks_max_19m"))

        val fakePayload = JSONObject().apply {
            put("message", "Mark this hour as travel slot")
            put("context", backendJson)
        }
        val prompt = OnDeviceAiFallback.buildAssistantChatPrompt(fakePayload)
        assertTrue(prompt.contains("mark_travel_slot"))
        assertTrue(prompt.contains("get_schedule"))
        assertTrue(prompt.contains("150 earned points"))
        assertTrue(prompt.contains("PENDING_SLOT_STATE"))
        assertFalse(prompt.contains("cannot execute purchases or grant exceptions offline"))
    }

    @Test
    fun quickActionCardYoutubeUnlockRespectsUnder20MinLimit() {
        val cards = GeminiHelpContextBuilder.buildQuickActionCards()
        val ytCard = cards.first { it.id == "unlock_youtube_temp" }
        assertTrue(ytCard.promptText.contains("15 minutes"))
        assertFalse(ytCard.promptText.contains("20 minutes"))
        assertTrue(cards.any { it.id == "mark_travel_slot" })
    }

    @Test
    fun parseModelDirectiveHandlesRawFencedClarifyAndDirectAnswer() {
        val raw = """{"type":"tool_call","tool":"mark_travel_slot","arguments":{"date":"TODAY","hour":16},"reason":"Going for travel"}"""
        val parsedRaw = GemmaActionDispatcher.parseModelDirective(raw)
        assertTrue(parsedRaw is GemmaActionDispatcher.ParsedModelDirective.ToolCall)
        assertEquals("mark_travel_slot", (parsedRaw as GemmaActionDispatcher.ParsedModelDirective.ToolCall).toolName)

        val fenced = "Sure, updating:\n```json\n{\"type\":\"clarify\",\"pending_intent\":\"TRAVEL_SLOT_CHANGE\",\"missing_slot\":\"hour\",\"question\":\"Which hour?\"}\n```"
        val parsedFenced = GemmaActionDispatcher.parseModelDirective(fenced)
        assertTrue(parsedFenced is GemmaActionDispatcher.ParsedModelDirective.Clarify)
        assertEquals("Which hour?", (parsedFenced as GemmaActionDispatcher.ParsedModelDirective.Clarify).question)

        val textOnly = GemmaActionDispatcher.parseModelDirective("You have 120 points today.")
        assertTrue(textOnly is GemmaActionDispatcher.ParsedModelDirective.DirectAnswer)
    }

    @Test
    fun travelSlotNaturalLanguageResolvesCurrentIstHourAndExplicitTime() {
        val chatContext = sampleChatContext()
        val (curHr, today) = GemmaActionDispatcher.currentIstHourAndDate()

        val currentDirective = GemmaActionDispatcher.resolveNaturalLanguageAction(
            context = null,
            conversationId = "conv_travel_1",
            message = "I am going for travel this hour can you mark it as travel slot",
            chatContext = chatContext,
            pendingState = null
        ) as? GemmaActionDispatcher.ParsedModelDirective.ToolCall
        assertNotNull(currentDirective)
        assertEquals("mark_travel_slot", currentDirective!!.toolName)
        assertEquals(today, currentDirective.arguments.optString("date"))
        assertEquals(curHr, currentDirective.arguments.optInt("hour"))

        val explicitDirective = GemmaActionDispatcher.resolveNaturalLanguageAction(
            context = null,
            conversationId = "conv_travel_2",
            message = "Mark 4 PM as travel slot",
            chatContext = chatContext,
            pendingState = null
        ) as? GemmaActionDispatcher.ParsedModelDirective.ToolCall
        assertNotNull(explicitDirective)
        assertEquals("mark_travel_slot", explicitDirective!!.toolName)
        assertEquals(16, explicitDirective.arguments.optInt("hour"))
    }

    @Test
    fun multiTurnSlotFillingAskThenConfirmResolvesTomorrowHour() {
        val chatContext = sampleChatContext()

        // Turn 1: Ambiguous travel slot request -> Clarify missing hour
        val turn1 = GemmaActionDispatcher.resolveNaturalLanguageAction(
            context = null,
            conversationId = "conv_multi_1",
            message = "Can you change slot to travel?",
            chatContext = chatContext,
            pendingState = null
        ) as? GemmaActionDispatcher.ParsedModelDirective.Clarify
        assertNotNull(turn1)
        assertEquals("TRAVEL_SLOT_CHANGE", turn1!!.pendingIntent)
        assertEquals("hour", turn1.missingSlot)

        // Turn 2: Follow-up message supplies date + time against persisted pending state
        val persistedState = JSONObject().apply {
            put("pending_intent", turn1.pendingIntent)
            put("missing_slot", turn1.missingSlot)
            put("known_args", turn1.knownArgs)
        }
        val turn2 = GemmaActionDispatcher.resolveNaturalLanguageAction(
            context = null,
            conversationId = "conv_multi_1",
            message = "Tomorrow 4 PM",
            chatContext = chatContext,
            pendingState = persistedState
        ) as? GemmaActionDispatcher.ParsedModelDirective.ToolCall
        assertNotNull(turn2)
        assertEquals("mark_travel_slot", turn2!!.toolName)
        assertEquals(16, turn2.arguments.optInt("hour"))
        assertEquals(GemmaActionDispatcher.tomorrowIstDate(), turn2.arguments.optString("date"))
    }

    @Test
    fun scheduleQueryAndCorePrivilegesMapToStructuredTools() {
        val chatContext = sampleChatContext()

        val sched = GemmaActionDispatcher.resolveNaturalLanguageAction(
            context = null,
            conversationId = "conv_ops",
            message = "Check today's schedule and tomorrow's schedule",
            chatContext = chatContext,
            pendingState = null
        ) as? GemmaActionDispatcher.ParsedModelDirective.ToolCall
        assertEquals("get_schedule", sched?.toolName)
        assertEquals("BOTH", sched?.arguments?.optString("date"))

        val bath = GemmaActionDispatcher.resolveNaturalLanguageAction(
            context = null,
            conversationId = "conv_ops",
            message = "Move my bath 2 to 8:30 PM",
            chatContext = chatContext,
            pendingState = null
        ) as? GemmaActionDispatcher.ParsedModelDirective.ToolCall
        assertEquals("change_bath_schedule", bath?.toolName)
        assertEquals(2, bath?.arguments?.optInt("occurrence"))
        assertEquals("20:30", bath?.arguments?.optString("new_time"))

        val gym = GemmaActionDispatcher.resolveNaturalLanguageAction(
            context = null,
            conversationId = "conv_ops",
            message = "Need a gym session today",
            chatContext = chatContext,
            pendingState = null
        ) as? GemmaActionDispatcher.ParsedModelDirective.ToolCall
        assertEquals("activate_gym_mode", gym?.toolName)

        val ig = GemmaActionDispatcher.resolveNaturalLanguageAction(
            context = null,
            conversationId = "conv_ops",
            message = "Can I use Instagram for 15 minutes?",
            chatContext = chatContext,
            pendingState = null
        ) as? GemmaActionDispatcher.ParsedModelDirective.ToolCall
        assertEquals("create_temporary_entitlement", ig?.toolName)
        assertEquals("INSTAGRAM", ig?.arguments?.optString("target"))
        assertEquals(15, ig?.arguments?.optInt("duration_minutes"))

        val coins = GemmaActionDispatcher.resolveNaturalLanguageAction(
            context = null,
            conversationId = "conv_ops",
            message = "Check my points and coin balance",
            chatContext = chatContext,
            pendingState = null
        ) as? GemmaActionDispatcher.ParsedModelDirective.ToolCall
        assertEquals("get_coin_balance", coins?.toolName)

        val points = GemmaActionDispatcher.resolveNaturalLanguageAction(
            context = null,
            conversationId = "conv_ops",
            message = "How many points do I have?",
            chatContext = chatContext,
            pendingState = null
        ) as? GemmaActionDispatcher.ParsedModelDirective.ToolCall
        assertEquals("get_points_balance", points?.toolName)
    }

    @Test
    fun bathEarlyOrLaterChatAsksForTimeThenCreatesPolicyCheckedChange() {
        val chatContext = sampleChatContext()
        val first = GemmaActionDispatcher.resolveNaturalLanguageAction(
            context = null,
            conversationId = "conv_bath_early",
            message = "I’m going for a bath earlier today",
            chatContext = chatContext,
            pendingState = null
        ) as? GemmaActionDispatcher.ParsedModelDirective.Clarify

        assertNotNull(first)
        assertEquals("BATH_TIMING_CHANGE", first!!.pendingIntent)
        assertEquals("new_time", first.missingSlot)
        assertEquals(1, first.knownArgs.optInt("occurrence"))
        assertTrue(first.question.contains("say “now.”"))

        val pending = JSONObject().apply {
            put("pending_intent", first.pendingIntent)
            put("missing_slot", first.missingSlot)
            put("known_args", first.knownArgs)
        }
        val second = GemmaActionDispatcher.resolveNaturalLanguageAction(
            context = null,
            conversationId = "conv_bath_early",
            message = "6:30 AM",
            chatContext = chatContext,
            pendingState = pending
        ) as? GemmaActionDispatcher.ParsedModelDirective.ToolCall

        assertNotNull(second)
        assertEquals("change_bath_schedule", second!!.toolName)
        assertEquals("06:30", second.arguments.optString("proposed_time"))
        assertEquals(first.knownArgs.optString("date"), second.arguments.optString("date"))
        assertTrue(second.arguments.optString("message").contains("Bath 1"))
        assertTrue(second.arguments.optString("reason").contains("earlier"))
    }

    @Test
    fun bathNowAndSecondBathLaterAreRecognized() {
        val chatContext = sampleChatContext()
        val nowResult = GemmaActionDispatcher.resolveNaturalLanguageAction(
            context = null,
            conversationId = "conv_bath_now",
            message = "I’m going to bath now",
            chatContext = chatContext,
            pendingState = null
        ) as? GemmaActionDispatcher.ParsedModelDirective.ToolCall
        assertNotNull(nowResult)
        assertEquals("change_bath_schedule", nowResult!!.toolName)
        assertTrue(nowResult.arguments.optString("proposed_time").matches(Regex("\\d{2}:\\d{2}")))

        val later = GemmaActionDispatcher.resolveNaturalLanguageAction(
            context = null,
            conversationId = "conv_bath_2",
            message = "I need to take my second bath later at 8:30 PM",
            chatContext = chatContext,
            pendingState = null
        ) as? GemmaActionDispatcher.ParsedModelDirective.ToolCall
        assertNotNull(later)
        assertEquals(2, later!!.arguments.optInt("occurrence"))
        assertEquals("20:30", later.arguments.optString("proposed_time"))
    }

    @Test
    fun intentClassificationHandlesScheduleQueriesAndTravelSlots() {
        val travel = GeminiAssistantEngine.classifyIntent("I am going for travel this hour can you mark it as travel slot")
        assertEquals(GeminiHelpChatModels.IntentCategory.TRAVEL_SLOT_CHANGE_REQUEST, travel.category)

        val sched = GeminiAssistantEngine.classifyIntent("Check today's schedule and tomorrow's schedule")
        assertEquals(GeminiHelpChatModels.IntentCategory.SCHEDULE_QUERY_REQUEST, sched.category)

        val ticket = GeminiAssistantEngine.classifyIntent("Book my train ticket for tomorrow Chennai to Bangalore")
        assertEquals(GeminiHelpChatModels.IntentCategory.TRAVEL_BOOKING_REQUEST, ticket.category)
        assertEquals(
            GeminiHelpChatModels.IntentCategory.BATH_TIMING_CHANGE_REQUEST,
            GeminiAssistantEngine.classifyIntent("I am going for a bath earlier today").category
        )
        assertEquals(
            GeminiHelpChatModels.IntentCategory.BATH_TIMING_CHANGE_REQUEST,
            GeminiAssistantEngine.classifyIntent("I need my bath later").category
        )
    }

    @Test
    fun chatQuickPromptsAndGymProofSubmissionClassifyDeterministically() {
        val chatContext = sampleChatContext()

        assertEquals(
            GeminiHelpChatModels.IntentCategory.POINTS_AND_COINS_QUERY,
            GeminiAssistantEngine.classifyIntent("Check my points and coins").category
        )
        assertEquals(
            GeminiHelpChatModels.IntentCategory.POINTS_AND_COINS_QUERY,
            GeminiAssistantEngine.classifyIntent("Why no points?").category
        )
        assertEquals(
            GeminiHelpChatModels.IntentCategory.PROOF_VALIDATION_AND_CLAIM_REQUEST,
            GeminiAssistantEngine.classifyIntent("Submitting proof for gym today").category
        )
        assertEquals(
            GeminiHelpChatModels.IntentCategory.PROOF_VALIDATION_AND_CLAIM_REQUEST,
            GeminiAssistantEngine.classifyIntent("Check my latest proof.").category
        )
        assertEquals(
            GeminiHelpChatModels.IntentCategory.GENERAL_HELP,
            GeminiAssistantEngine.classifyIntent("Why was my proof rejected?").category
        )

        val gymProof = GemmaActionDispatcher.resolveNaturalLanguageAction(
            context = null,
            conversationId = "conv_proof",
            message = "Submitting proof for gym today",
            chatContext = chatContext,
            pendingState = null
        ) as? GemmaActionDispatcher.ParsedModelDirective.ToolCall
        assertEquals("validate_evidence", gymProof?.toolName)

        val ptsCoins = GemmaActionDispatcher.resolveNaturalLanguageAction(
            context = null,
            conversationId = "conv_pts",
            message = "Check my points and coins",
            chatContext = chatContext,
            pendingState = null
        ) as? GemmaActionDispatcher.ParsedModelDirective.ToolCall
        assertEquals("get_coin_balance", ptsCoins?.toolName)
    }
}
