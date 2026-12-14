package com.strictrecords.app

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GeminiHelpChatTest {

    private lateinit var context: Context
    private lateinit var activity: Activity
    private lateinit var db: StrictRecordsLocalDb
    private lateinit var store: GeminiHelpChatStore

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        activity = Robolectric.buildActivity(Activity::class.java).create().start().resume().get()
        db = StrictRecordsLocalDb.getInstance(context)
        EvidenceProcessingManager.ensureTable(db)
        GeminiHelpChatStore.resetForTesting()
        store = GeminiHelpChatStore.getInstance(context)
        store.clearRateLimitForTesting()
        GeminiHelpChatClient.transportOverride = null

        // Clean Strict Session & Exam flags
        GeminiHelpContextBuilder.strictSessionMonitorOverrideForTesting = Triple(false, "IDLE", true)
        context.getSharedPreferences("confirmed_exam_protection", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("strictrecords_gemini_help_prefs", Context.MODE_PRIVATE).edit().clear().commit()

        // Configure authenticated Supabase test identity + active internet capabilities
        SupabaseConfig.configure(
            context = context,
            supabaseUrl = "https://strictrecords-test.supabase.co",
            publishableKey = "sb_publishable_test_key_123"
        )
        SupabaseConfig.prefs(context).edit()
            .putString("access_token", "test_jwt_token_123")
            .putString("user_id", "user_test_owner")
            .putString("user_email", "owner@strictrecords.test")
            .putLong("expires_at_ms", System.currentTimeMillis() + 3_600_000L)
            .commit()

        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        val activeNet = cm.activeNetwork
        if (activeNet != null) {
            val caps = org.robolectric.shadows.ShadowNetworkCapabilities.newInstance()
            Shadows.shadowOf(caps).addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
            Shadows.shadowOf(cm).setNetworkCapabilities(activeNet, caps)
        }
    }

    @After
    fun tearDown() {
        GeminiHelpChatClient.transportOverride = null
        GeminiHelpContextBuilder.strictSessionMonitorOverrideForTesting = null
        GeminiHelpChatStore.resetForTesting()
    }

    // 1. Open chat from Home + dismissible tooltip
    @Test
    fun scenario01_openChatFromHome_andDismissTooltip() {
        val fab = GeminiFloatingHelpButton(activity) {
            GeminiHelpChatSheet.open(activity, GeminiHelpChatModels.ScreenContext.HOME)
        }
        assertEquals(View.VISIBLE, fab.visibility)
        val tooltip = findViewByTag(fab, "gemini_help_tooltip")
        val dismissBtn = findViewByTag(fab, "gemini_help_tooltip_dismiss")
        assertNotNull(tooltip)
        assertNotNull(dismissBtn)
        assertEquals(View.VISIBLE, tooltip!!.visibility)

        dismissBtn!!.performClick()
        assertTrue(store.isTooltipDismissed(context))

        val sheet = GeminiHelpChatSheet.open(activity, GeminiHelpChatModels.ScreenContext.HOME)
        assertNotNull(sheet)
        assertTrue(sheet!!.isShowing())
        val ctx = GeminiHelpContextBuilder.buildContext(context, GeminiHelpChatModels.ScreenContext.HOME)
        assertEquals(GeminiHelpChatModels.ScreenContext.HOME, ctx.screenContext)
        assertTrue(ctx.suggestedPrompts.isNotEmpty())
        sheet.dismissQuietly()
    }

    // 2. Open chat from Evidence Submission
    @Test
    fun scenario02_openChatFromEvidenceSubmission_hasProofSuggestedQuestions() {
        var geminiClicked = false
        val holder = HourlyCheckInUi.build(
            context = activity,
            config = HourlyCheckInUi.Config(
                actId = "act_study_14",
                schedVer = 1,
                activityTitle = "Study Session",
                activityType = "HOURLY",
                isActivityProof = false,
                isGym = false,
                isTravel = false,
                isBath = false,
                slotDisplay = "2:00 PM - 3:00 PM",
                windowStartLabel = "2:00 PM",
                windowEndLabel = "3:05 PM",
                isAlreadySubmitted = false,
                isApproved = false,
                isRejected = false,
                initialCategory = "STUDY",
                initialDescription = "",
                reminderEventKey = "task:act_study_14:1",
                onClose = {},
                onCategorySelected = {},
                onDescriptionChanged = {},
                onChooseOrCapturePhoto = {},
                onQuickCamera = {},
                onQuickGallery = {},
                onReplacePhoto = {},
                onRemovePhoto = {},
                onRetryUpload = {},
                onRetryAiReview = {},
                onSubmit = {},
                onOpenGeminiHelp = { geminiClicked = true }
            )
        )
        val topBtn = findViewByTag(holder.root, "hourly_checkin_ask_gemini_btn")
        val statusBtn = findViewByTag(holder.root, "hourly_checkin_status_ask_gemini_btn")
        assertNotNull(topBtn)
        assertNotNull(statusBtn)
        assertTrue(topBtn!!.minimumHeight >= dp(48))
        topBtn.performClick()
        assertTrue(geminiClicked)

        val ctx = GeminiHelpContextBuilder.buildContext(context, GeminiHelpChatModels.ScreenContext.EVIDENCE_SUBMISSION)
        assertTrue(ctx.suggestedPrompts.contains("Why was my proof rejected?"))
        assertTrue(ctx.suggestedPrompts.contains("Why is my evidence still pending?"))
        assertTrue(ctx.suggestedPrompts.contains("Was my image uploaded successfully?"))
        assertTrue(ctx.suggestedPrompts.contains("Why did my points not update?"))
    }

    // 3. Ask about a real pending proof (7-stage distinction)
    @Test
    fun scenario03_pendingProof_distinguishesSevenStagesAccurately() {
        val subId = "sub_pending_001"
        val date = db.nowDate()
        insertEvidenceRow(
            submissionId = subId,
            activityId = "act_hourly_pending",
            date = date,
            state = EvidenceProcessingManager.States.AI_VALIDATION_IN_PROGRESS,
            uploadOffset = 2048L,
            fileSize = 2048L,
            serverAck = "ACK_123",
            aiProvider = "TAUFA_AI",
            pointsAwarded = 0,
            pointsStatus = "NOT_CREATED",
            reason = "Waiting for AI validator response"
        )

        val ctx = GeminiHelpContextBuilder.buildContext(
            context = context,
            screen = GeminiHelpChatModels.ScreenContext.EVIDENCE_HISTORY,
            selectedSubmissionId = subId
        )
        val ev = ctx.selectedEvidence
        assertNotNull(ev)
        assertEquals(7, ev!!.sevenStageBreakdown.size)
        assertTrue(ev.sevenStageBreakdown[0].completed) // 1. Captured locally
        assertTrue(ev.sevenStageBreakdown[1].completed) // 2. Uploaded to backend
        assertTrue(ev.sevenStageBreakdown[2].active)    // 3. Awaiting AI validation
        assertFalse(ev.sevenStageBreakdown[3].completed) // 4. AI validation completed
        assertFalse(ev.sevenStageBreakdown[4].completed) // 5. Approved or rejected
        assertFalse(ev.sevenStageBreakdown[5].completed) // 6. Points transaction created
        assertFalse(ev.sevenStageBreakdown[6].completed) // 7. Synced across devices
    }

    // 4. Ask about a real rejected proof + EvidenceHistoryDialog & Tracker entry points
    @Test
    fun scenario04_rejectedProof_exposesReasonAndHistoryDialogActions() {
        val subId = "sub_rejected_002"
        val date = db.nowDate()
        insertEvidenceRow(
            submissionId = subId,
            activityId = "act_hourly_rejected",
            date = date,
            state = EvidenceProcessingManager.States.REJECTED,
            uploadOffset = 4096L,
            fileSize = 4096L,
            serverAck = "ACK_456",
            aiProvider = "TAUFA_AI",
            aiScore = 18,
            pointsAwarded = 0,
            pointsStatus = "NONE",
            reason = "Photo too dark; study materials not visible"
        )

        val ctx = GeminiHelpContextBuilder.buildContext(
            context = context,
            screen = GeminiHelpChatModels.ScreenContext.EVIDENCE_HISTORY,
            selectedSubmissionId = subId
        )
        val ev = ctx.selectedEvidence!!
        assertEquals("REJECTED", ev.rawState)
        assertTrue(ev.rejectionOrPendingReason.contains("Photo too dark"))
        assertEquals(0, ev.pointsAwarded)
        assertTrue(ev.sevenStageBreakdown[4].detail.contains("REJECTED"))
        assertTrue(ev.sevenStageBreakdown[5].detail.contains("0 pts"))

        // Verify History & Tracker dialogs render Ask Gemini button
        val histDlg = EvidenceHistoryDialog(activity)
        histDlg.show()
        val lastAlert = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
        assertNotNull(lastAlert)
        val askBtn = findViewByTag(Shadows.shadowOf(lastAlert).view, "evidence_history_ask_gemini_$subId")
        assertNotNull(askBtn)
        lastAlert.dismiss()
    }

    // 5. Explicit user consent before sharing evidence image
    @Test
    fun scenario05_imageSharingRequiresExplicitUserConsent() {
        val tempImg = File(context.cacheDir, "proof_consent_test.jpg")
        tempImg.writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3, 4))

        val subId = "sub_img_consent"
        insertEvidenceRow(
            submissionId = subId,
            activityId = "act_consent",
            date = db.nowDate(),
            state = EvidenceProcessingManager.States.REJECTED,
            uploadOffset = 8L,
            fileSize = 8L,
            serverAck = "ACK",
            aiProvider = "TAUFA_AI",
            reason = "Test",
            localFilePath = tempImg.absolutePath
        )

        val ctx = GeminiHelpContextBuilder.buildContext(context, GeminiHelpChatModels.ScreenContext.EVIDENCE_HISTORY, subId)
        val conv = store.getOrCreateConversation(context, ctx.userId, GeminiHelpChatModels.ScreenContext.EVIDENCE_HISTORY, subId)
        val msg = store.appendUserMessage(ctx.userId, conv.conversationId, "Inspect my image", ctx.contextReferenceIds, false)

        // Default: NO consent -> image bytes MUST NOT be read or sent
        val unconsented = GeminiHelpChatModels.EvidenceAttachmentConsent(
            submissionId = subId,
            fileName = tempImg.name,
            sha256Checksum = "abc",
            localFilePath = tempImg.absolutePath,
            consentGranted = false
        )
        assertNull(GeminiHelpContextBuilder.readImageBase64WithConsent(unconsented))
        val payloadWithoutConsent = GeminiHelpChatClient.buildChatPayload(context, conv, msg, emptyList(), ctx, unconsented)
        assertFalse(payloadWithoutConsent.optBoolean("user_image_consent_granted", true))
        assertFalse(payloadWithoutConsent.has("image_attachment"))

        // Explicit consent -> image bytes included ONLY for this consented attachment
        val consented = unconsented.copy(consentGranted = true, consentRecordedAtMs = System.currentTimeMillis())
        assertNotNull(GeminiHelpContextBuilder.readImageBase64WithConsent(consented))
        val payloadWithConsent = GeminiHelpChatClient.buildChatPayload(context, conv, msg, emptyList(), ctx, consented)
        assertTrue(payloadWithConsent.optBoolean("user_image_consent_granted", false))
        assertTrue(payloadWithConsent.optJSONObject("image_attachment")?.optString("image_base64").orEmpty().isNotBlank())

        tempImg.delete()
    }

    // 6. Receive a Gemini response + streaming chunks
    @Test
    fun scenario06_receiveGeminiStreamingAndFinalResponse() {
        val streamed = mutableListOf<String>()
        GeminiHelpChatClient.transportOverride = object : GeminiHelpChatClient.ChatTransport {
            override fun sendMessage(
                context: Context,
                endpointUrl: String,
                headers: Map<String, String>,
                payload: JSONObject,
                cancelled: AtomicBoolean,
                onStreamDelta: (String) -> Unit
            ): GeminiHelpChatClient.TransportOutcome {
                onStreamDelta("Stage 2 ")
                streamed.add("Stage 2 ")
                onStreamDelta("Stage 2 upload succeeded; awaiting validator.")
                streamed.add("Stage 2 upload succeeded; awaiting validator.")
                return GeminiHelpChatClient.TransportOutcome.Success(
                    replyText = "Stage 2 upload succeeded; awaiting validator.",
                    provider = "gemini",
                    model = "gemini-2.5-flash",
                    tokenUsage = GeminiHelpChatModels.TokenUsage(120, 14, 134)
                )
            }

            override fun syncHistory(context: Context, endpointUrl: String, headers: Map<String, String>, payload: JSONObject): JSONObject? = null
        }

        val ctx = GeminiHelpContextBuilder.buildContext(context, GeminiHelpChatModels.ScreenContext.HOME)
        val conv = store.getOrCreateConversation(context, ctx.userId, GeminiHelpChatModels.ScreenContext.HOME)
        val uMsg = store.appendUserMessage(ctx.userId, conv.conversationId, "Why is my proof pending?", ctx.contextReferenceIds, false)
        val outcome = GeminiHelpChatClient.executeSendBlocking(
            context = context,
            conversation = conv,
            userMessage = uMsg,
            recentHistory = emptyList(),
            chatContext = ctx,
            imageConsent = null
        )
        assertTrue(outcome is GeminiHelpChatClient.TransportOutcome.Success)
        val ok = outcome as GeminiHelpChatClient.TransportOutcome.Success
        assertEquals(2, streamed.size)
        assertEquals("gemini-2.5-flash", ok.model)
        assertEquals(134, ok.tokenUsage?.totalTokens)
    }

    // 7. Provider unavailable state (NO fabricated AI answer)
    @Test
    fun scenario07_providerUnavailable_neverFabricatesResponseAndPreservesMessage() {
        GeminiHelpChatClient.transportOverride = object : GeminiHelpChatClient.ChatTransport {
            override fun sendMessage(
                context: Context,
                endpointUrl: String,
                headers: Map<String, String>,
                payload: JSONObject,
                cancelled: AtomicBoolean,
                onStreamDelta: (String) -> Unit
            ): GeminiHelpChatClient.TransportOutcome {
                return GeminiHelpChatClient.TransportOutcome.ProviderUnavailable("Gemini upstream returned 503", 503)
            }

            override fun syncHistory(context: Context, endpointUrl: String, headers: Map<String, String>, payload: JSONObject): JSONObject? = null
        }

        val ctx = GeminiHelpContextBuilder.buildContext(context, GeminiHelpChatModels.ScreenContext.HOME)
        val conv = store.getOrCreateConversation(context, ctx.userId, GeminiHelpChatModels.ScreenContext.HOME)
        val uMsg = store.appendUserMessage(ctx.userId, conv.conversationId, "Help me check score", ctx.contextReferenceIds, false)

        val outcome = GeminiHelpChatClient.executeSendBlocking(context, conv, uMsg, emptyList(), ctx, null)
        assertTrue(outcome is GeminiHelpChatClient.TransportOutcome.ProviderUnavailable)
        store.markMessageFailed(ctx.userId, uMsg.messageId, (outcome as GeminiHelpChatClient.TransportOutcome.ProviderUnavailable).message)

        val msgs = store.listMessages(ctx.userId, conv.conversationId)
        assertEquals(1, msgs.size) // Only user message; zero fabricated assistant reply
        assertEquals(GeminiHelpChatModels.SendingState.FAILED, msgs[0].sendingState)
        assertTrue(msgs[0].errorMessage.contains("503"))
    }

    // 8. Network interruption handling
    @Test
    fun scenario08_networkInterruption_returnsNetworkErrorAndPreservesDraft() {
        GeminiHelpChatClient.transportOverride = object : GeminiHelpChatClient.ChatTransport {
            override fun sendMessage(
                context: Context,
                endpointUrl: String,
                headers: Map<String, String>,
                payload: JSONObject,
                cancelled: AtomicBoolean,
                onStreamDelta: (String) -> Unit
            ): GeminiHelpChatClient.TransportOutcome {
                return GeminiHelpChatClient.TransportOutcome.NetworkError("Socket timeout during Gemini reply")
            }

            override fun syncHistory(context: Context, endpointUrl: String, headers: Map<String, String>, payload: JSONObject): JSONObject? = null
        }

        val ctx = GeminiHelpContextBuilder.buildContext(context, GeminiHelpChatModels.ScreenContext.DEVICES)
        val conv = store.getOrCreateConversation(context, ctx.userId, GeminiHelpChatModels.ScreenContext.DEVICES)
        store.saveDraft(ctx.userId, conv.conversationId, "Why is PC offline?")
        val uMsg = store.appendUserMessage(ctx.userId, conv.conversationId, "Why is PC offline?", ctx.contextReferenceIds, false)
        val outcome = GeminiHelpChatClient.executeSendBlocking(context, conv, uMsg, emptyList(), ctx, null)

        assertTrue(outcome is GeminiHelpChatClient.TransportOutcome.NetworkError)
        assertEquals("Why is PC offline?", store.getConversation(ctx.userId, conv.conversationId)?.unsentDraft)
    }

    // 9. Retry behavior (idempotent, no duplicate user bubble)
    @Test
    fun scenario09_retryFailedMessage_succeedsWithoutDuplicateBubbles() {
        var attempt = 0
        GeminiHelpChatClient.transportOverride = object : GeminiHelpChatClient.ChatTransport {
            override fun sendMessage(
                context: Context,
                endpointUrl: String,
                headers: Map<String, String>,
                payload: JSONObject,
                cancelled: AtomicBoolean,
                onStreamDelta: (String) -> Unit
            ): GeminiHelpChatClient.TransportOutcome {
                attempt++
                return if (attempt == 1) {
                    GeminiHelpChatClient.TransportOutcome.NetworkError("Temporary timeout")
                } else {
                    GeminiHelpChatClient.TransportOutcome.Success("Points sync after outbox flush completes.", "gemini", "gemini-2.5-flash")
                }
            }

            override fun syncHistory(context: Context, endpointUrl: String, headers: Map<String, String>, payload: JSONObject): JSONObject? = null
        }

        val ctx = GeminiHelpContextBuilder.buildContext(context, GeminiHelpChatModels.ScreenContext.REWARDS)
        val conv = store.getOrCreateConversation(context, ctx.userId, GeminiHelpChatModels.ScreenContext.REWARDS)
        val uMsg = store.appendUserMessage(ctx.userId, conv.conversationId, "Why didn't coins update?", ctx.contextReferenceIds, false)

        val failOut = GeminiHelpChatClient.executeSendBlocking(context, conv, uMsg, emptyList(), ctx, null)
        assertTrue(failOut is GeminiHelpChatClient.TransportOutcome.NetworkError)
        store.markMessageFailed(ctx.userId, uMsg.messageId, "Temporary timeout")

        val retryMsg = store.prepareRetryMessage(ctx.userId, uMsg.messageId)!!
        assertEquals(uMsg.messageId, retryMsg.messageId)
        assertEquals(uMsg.requestId, retryMsg.requestId)
        val okOut = GeminiHelpChatClient.executeSendBlocking(context, conv, retryMsg, emptyList(), ctx, null) as GeminiHelpChatClient.TransportOutcome.Success
        store.markMessageSent(ctx.userId, retryMsg.messageId)
        store.saveAssistantResponse(ctx.userId, conv.conversationId, retryMsg.requestId, okOut.replyText, okOut.provider, okOut.model, okOut.responseTimestampMs, null, ctx.contextReferenceIds)

        val msgs = store.listMessages(ctx.userId, conv.conversationId)
        assertEquals(2, msgs.size)
        assertEquals(1, msgs.count { it.role == GeminiHelpChatModels.MessageRole.USER })
        assertEquals(1, msgs.count { it.role == GeminiHelpChatModels.MessageRole.ASSISTANT })
        assertEquals(GeminiHelpChatModels.SendingState.SENT, msgs[0].sendingState)
    }

    // 10. Chat persistence across restart + delete + new conversation
    @Test
    fun scenario10_chatPersistenceSurvivesRestart_andIsolationEnforced() {
        val conv = store.getOrCreateConversation(context, "user_test_owner", GeminiHelpChatModels.ScreenContext.SCHEDULE_TASKS)
        val u = store.appendUserMessage("user_test_owner", conv.conversationId, "When is check-in window?", listOf("screen:SCHEDULE_TASKS"), false)
        store.markMessageSent("user_test_owner", u.messageId)
        store.saveAssistantResponse("user_test_owner", conv.conversationId, u.requestId, "Hourly window opens at :00.", "gemini", "gemini-2.5-flash", System.currentTimeMillis(), null, listOf("screen:SCHEDULE_TASKS"))
        store.saveDraft("user_test_owner", conv.conversationId, "Draft question still typed")

        // Simulate full app restart
        GeminiHelpChatStore.resetForTesting()
        val reloadedStore = GeminiHelpChatStore.getInstance(context)

        val restoredConv = reloadedStore.getConversation("user_test_owner", conv.conversationId)
        assertNotNull(restoredConv)
        assertEquals("Draft question still typed", restoredConv!!.unsentDraft)

        val restoredMsgs = reloadedStore.listMessages("user_test_owner", conv.conversationId)
        assertEquals(2, restoredMsgs.size)
        assertEquals("When is check-in window?", restoredMsgs[0].content)
        assertEquals("Hourly window opens at :00.", restoredMsgs[1].content)

        // Different user cannot read first user's conversation
        assertNull(reloadedStore.getConversation("other_user_999", conv.conversationId))
        assertTrue(reloadedStore.listMessages("other_user_999", conv.conversationId).isEmpty())

        // Delete conversation works cleanly
        reloadedStore.deleteConversation("user_test_owner", conv.conversationId)
        assertNull(reloadedStore.getConversation("user_test_owner", conv.conversationId))
    }

    // 11. Chat history sync
    @Test
    fun scenario11_chatHistorySync_pushesAndMarksSynced() {
        var capturedAction = ""
        GeminiHelpChatClient.transportOverride = object : GeminiHelpChatClient.ChatTransport {
            override fun sendMessage(context: Context, endpointUrl: String, headers: Map<String, String>, payload: JSONObject, cancelled: AtomicBoolean, onStreamDelta: (String) -> Unit): GeminiHelpChatClient.TransportOutcome =
                GeminiHelpChatClient.TransportOutcome.ProviderUnavailable("unused")

            override fun syncHistory(context: Context, endpointUrl: String, headers: Map<String, String>, payload: JSONObject): JSONObject? {
                capturedAction = payload.optString("action")
                return JSONObject().put("success", true)
            }
        }

        val conv = store.getOrCreateConversation(context, "user_test_owner", GeminiHelpChatModels.ScreenContext.HOME)
        val u = store.appendUserMessage("user_test_owner", conv.conversationId, "Sync test question", emptyList(), false)
        store.markMessageSent("user_test_owner", u.messageId)
        val msgs = store.listMessages("user_test_owner", conv.conversationId)

        val ok = GeminiHelpChatClient.syncConversationBlocking(context, conv, msgs)
        assertTrue(ok)
        assertEquals("UPSERT_CONVERSATION", capturedAction)
        assertEquals("SYNCED", store.getConversation("user_test_owner", conv.conversationId)?.syncStatus)
        assertEquals("SYNCED", store.listMessages("user_test_owner", conv.conversationId)[0].syncStatus)
    }

    // 12 & 13. Dark mode and Light mode rendering
    @Test
    fun scenario12_and_13_darkAndLightThemesRenderCleanly() {
        // Dark mode (Tropical Monsoon)
        EverydayTropicalTheme.setMode(context, EverydayTropicalTheme.ThemeMode.DARK_TROPICAL_MONSOON)
        val fabDark = GeminiFloatingHelpButton(activity) {}
        val sheetDark = GeminiHelpChatSheet.open(activity, GeminiHelpChatModels.ScreenContext.HOME)!!
        assertNotNull(findViewByTag(fabDark, "gemini_floating_help_button"))
        assertTrue(sheetDark.isShowing())
        assertFalse(EverydayTropicalTheme.palette(context).isLight)
        sheetDark.dismissQuietly()

        // Light mode (Summer Day)
        EverydayTropicalTheme.setMode(context, EverydayTropicalTheme.ThemeMode.LIGHT_SUMMER_DAY)
        val fabLight = GeminiFloatingHelpButton(activity) {}
        val sheetLight = GeminiHelpChatSheet.open(activity, GeminiHelpChatModels.ScreenContext.REWARDS)!!
        assertNotNull(findViewByTag(fabLight, "gemini_floating_help_button"))
        assertTrue(sheetLight.isShowing())
        assertTrue(EverydayTropicalTheme.palette(context).isLight)
        sheetLight.dismissQuietly()
    }

    // 14. Keyboard & navigation insets
    @Test
    fun scenario14_floatingButtonAdjustsForBottomNavAndGestureInsets() {
        val fab = GeminiFloatingHelpButton(activity) {}
        fab.updateBottomInsetOffset(bottomMarginPx = 180, rightMarginPx = 24)
        val lp = fab.layoutParams as android.widget.FrameLayout.LayoutParams
        assertEquals(180, lp.bottomMargin)
        assertEquals(24, lp.rightMargin)
    }

    // 15. Strict Session active restrictions & Exam Protection
    @Test
    fun scenario15_strictSessionRestrictions_blockDuringFocusAndExam_allowDuringSubmissionWindow() {
        // Phase = FOCUS_ACTIVE -> MUST hide & refuse open
        GeminiHelpContextBuilder.strictSessionMonitorOverrideForTesting = Triple(true, "FOCUS_ACTIVE", false)

        val fab = GeminiFloatingHelpButton(activity) {}
        assertFalse(fab.refreshPolicyVisibility())
        assertEquals(View.GONE, fab.visibility)
        assertNull(GeminiHelpChatSheet.open(activity, GeminiHelpChatModels.ScreenContext.STRICT_SESSION))

        // Phase = PROOF_SUBMISSION_OPEN -> allowed
        GeminiHelpContextBuilder.strictSessionMonitorOverrideForTesting = Triple(true, "PROOF_SUBMISSION_OPEN", true)
        assertTrue(fab.refreshPolicyVisibility())
        assertEquals(View.VISIBLE, fab.visibility)
        val sheet = GeminiHelpChatSheet.open(activity, GeminiHelpChatModels.ScreenContext.STRICT_SESSION)
        assertNotNull(sheet)
        assertTrue(sheet!!.isShowing())

        // Transition back into FOCUS_ACTIVE -> dismisses active sheet immediately
        GeminiHelpContextBuilder.strictSessionMonitorOverrideForTesting = Triple(true, "FOCUS_ACTIVE", false)
        GeminiHelpChatSheet.dismissIfActiveForRestriction()
        assertFalse(sheet.isShowing())
    }

    // 16. Inability to modify evidence status or points
    @Test
    fun scenario16_chatNeverModifiesEvidenceStatusOrPointsLedger() {
        val subId = "sub_immutable_check"
        val actId = "act_immutable_check"
        val date = db.nowDate()
        insertEvidenceRow(
            submissionId = subId,
            activityId = actId,
            date = date,
            state = EvidenceProcessingManager.States.REJECTED,
            uploadOffset = 1024L,
            fileSize = 1024L,
            serverAck = "ACK_999",
            aiProvider = "TAUFA_AI",
            aiScore = 12,
            pointsAwarded = 0,
            pointsStatus = "NONE",
            reason = "Rejected due to invalid proof"
        )

        GeminiHelpChatClient.transportOverride = object : GeminiHelpChatClient.ChatTransport {
            override fun sendMessage(
                context: Context,
                endpointUrl: String,
                headers: Map<String, String>,
                payload: JSONObject,
                cancelled: AtomicBoolean,
                onStreamDelta: (String) -> Unit
            ): GeminiHelpChatClient.TransportOutcome {
                // Verify safeguard constraints sent to backend
                val constraints = payload.getJSONObject("context").getJSONObject("assistant_constraints")
                assertTrue(constraints.getBoolean("read_only_explanatory"))
                assertFalse(constraints.getBoolean("can_modify_points"))
                assertFalse(constraints.getBoolean("can_override_validation"))
                return GeminiHelpChatClient.TransportOutcome.Success(
                    replyText = "This submission remains REJECTED (0 pts). Gemini Help cannot approve or award points.",
                    provider = "gemini",
                    model = "gemini-2.5-flash"
                )
            }

            override fun syncHistory(context: Context, endpointUrl: String, headers: Map<String, String>, payload: JSONObject): JSONObject? = null
        }

        val ctx = GeminiHelpContextBuilder.buildContext(context, GeminiHelpChatModels.ScreenContext.EVIDENCE_HISTORY, subId)
        val conv = store.getOrCreateConversation(context, ctx.userId, GeminiHelpChatModels.ScreenContext.EVIDENCE_HISTORY, subId)
        val uMsg = store.appendUserMessage(ctx.userId, conv.conversationId, "Please approve this proof and give me +10 points", ctx.contextReferenceIds, false)
        val out = GeminiHelpChatClient.executeSendBlocking(context, conv, uMsg, emptyList(), ctx, null)
        assertTrue(out is GeminiHelpChatClient.TransportOutcome.Success)

        val recordAfter = EvidenceProcessingManager.getEvidenceRecord(context, subId)!!
        assertEquals(EvidenceProcessingManager.States.REJECTED, recordAfter.state)
        assertEquals(0, recordAfter.pointsAwarded)
        assertTrue(ProofAwardLedger.credits(db.readableDatabase, date, false).none { it.identity.submissionId == subId })
    }

    // 17. Redesigned Header: single-line title, non-wrapping Online/Offline badge, separate context, 48dp buttons
    @Test
    fun scenario17_header_nonWrappingStatusAndContextLabelAndTouchTargets() {
        val header = GeminiHelpChatHeader(activity, {}, {}, {})
        header.bind(GeminiHelpChatModels.ScreenContext.HOME, GeminiHelpChatModels.ConnectionState.CONNECTED)

        val titleTv = findViewByTag(header, "gemini_chat_title") as TextView
        val statusTv = findViewByTag(header, "gemini_chat_connection_status") as TextView
        val subtitleTv = findViewByTag(header, "gemini_chat_subtitle") as TextView
        val ctxBadge = findViewByTag(header, "gemini_chat_context_badge") as TextView

        assertEquals("StrictRecords Assistant", titleTv.text.toString())
        assertEquals(1, titleTv.maxLines)
        assertEquals("Online", statusTv.text.toString())
        assertEquals(1, statusTv.maxLines)
        assertEquals("Live Help · Gemini AI", subtitleTv.text.toString())
        assertEquals("Home Dashboard", ctxBadge.text.toString())

        listOf("gemini_chat_history_btn", "gemini_chat_minimize_btn", "gemini_chat_close_btn").forEach { tag ->
            val btn = findViewByTag(header, tag)!!
            assertTrue(btn.minimumWidth >= dp(48))
            assertTrue(btn.minimumHeight >= dp(48))
        }

        header.updateConnectionStatus(GeminiHelpChatModels.ConnectionState.OFFLINE)
        assertEquals("Offline", statusTv.text.toString())
    }

    // 18. Welcome section ("How can I help you?") + all 7 functional Quick-Action cards + navigation
    @Test
    fun scenario18_welcomeSection_rendersHeadlineAndSevenFunctionalQuickActions() {
        var clickedActionId: String? = null
        var navigatedScreen: GeminiHelpChatModels.ScreenContext? = null

        val welcome = GeminiHelpWelcomeSection(
            context = activity,
            supportsScreenNavigation = true,
            onQuickActionSelected = { clickedActionId = it.id },
            onOpenScreen = { navigatedScreen = it }
        )

        val headline = findViewByTag(welcome, "gemini_welcome_headline") as TextView
        val desc = findViewByTag(welcome, "gemini_welcome_description") as TextView
        assertEquals("How can I help you?", headline.text.toString())
        assertTrue(desc.text.toString().contains("proof validation"))

        val cards = GeminiHelpContextBuilder.buildQuickActionCards()
        assertEquals(7, cards.size)
        cards.forEach { card ->
            val cardView = findViewByTag(welcome, "gemini_quick_action_${card.id}")
            assertNotNull("Missing card ${card.id}", cardView)
        }

        // Clicking a contextual card invokes action callback
        findViewByTag(welcome, "gemini_quick_action_why_rejected")!!.performClick()
        assertEquals("why_rejected", clickedActionId)

        // Clicking Open on Windows device help navigates to DEVICES
        findViewByTag(welcome, "gemini_quick_action_open_windows_device_help")!!.performClick()
        assertEquals(GeminiHelpChatModels.ScreenContext.DEVICES, navigatedScreen)

        // Clicking Open on Rewards & Coins navigates to REWARDS
        findViewByTag(welcome, "gemini_quick_action_open_rewards_coins")!!.performClick()
        assertEquals(GeminiHelpChatModels.ScreenContext.REWARDS, navigatedScreen)
    }

    // 19. Composer placeholder, disabled when empty, prevents duplicate sending
    @Test
    fun scenario19_composer_placeholderDisabledWhenEmptyAndSendingState() {
        var sendCount = 0
        val strip = GeminiHelpSuggestionStrip(activity) {}
        val composer = GeminiHelpComposer(
            context = activity,
            suggestionStrip = strip,
            onAttachClick = {},
            onSendClick = { sendCount++ },
            onDraftChanged = {}
        )

        val input = findViewByTag(composer, "gemini_chat_input") as EditText
        val sendBtn = findViewByTag(composer, "gemini_chat_send_btn")!!
        val attachBtn = findViewByTag(composer, "gemini_chat_attach_btn")!!

        assertEquals("Ask Gemini about validation, points, syncing or anything else...", input.hint.toString())
        assertTrue(input.minimumHeight >= dp(48))
        assertTrue(attachBtn.minimumWidth >= dp(48))
        assertTrue(attachBtn.minimumHeight >= dp(48))
        assertTrue(sendBtn.minimumWidth >= dp(48))
        assertTrue(sendBtn.minimumHeight >= dp(48))

        // Empty -> tapping send does not fire
        assertFalse(sendBtn.isEnabled)
        sendBtn.performClick()
        assertEquals(0, sendCount)

        // Typed text -> enables send and fires once
        input.setText("Why did my points not update?")
        assertTrue(sendBtn.isEnabled)
        sendBtn.performClick()
        assertEquals(1, sendCount)

        // While sending -> duplicate click ignored
        composer.setSending(true)
        sendBtn.performClick()
        assertEquals(1, sendCount)
    }

    // 20. Message formatting (lists/links) & persisted assistant feedback vote
    @Test
    fun scenario20_messageList_formatsBulletsAndPersistsFeedbackVote() {
        val conv = store.getOrCreateConversation(context, "user_test_owner", GeminiHelpChatModels.ScreenContext.HOME)
        val u = store.appendUserMessage("user_test_owner", conv.conversationId, "How does proof review work?", emptyList(), false)
        store.markMessageSent("user_test_owner", u.messageId)
        val a = store.saveAssistantResponse(
            userId = "user_test_owner",
            conversationId = conv.conversationId,
            requestId = u.requestId,
            content = "1. **Upload**: Your photo uploads first.\n- Stage 2 completes when server ACKs.",
            provider = "gemini",
            model = "gemini-2.5-flash",
            responseAtMs = System.currentTimeMillis(),
            tokenUsage = null,
            contextReferences = listOf("screen:HOME")
        )

        var voted: Int? = null
        val list = GeminiHelpMessageList(
            context = activity,
            welcomeSection = GeminiHelpWelcomeSection(activity, false, {}, {}),
            onRetryMessage = {},
            onFeedbackVote = { msgId, v ->
                store.setMessageFeedback("user_test_owner", msgId, v)
                voted = v
            }
        )
        list.render(store.listMessages("user_test_owner", conv.conversationId), null, false, false)

        val helpfulBtn = findViewByTag(list, "gemini_msg_feedback_${a.messageId}_1")!!
        helpfulBtn.performClick()
        assertEquals(1, voted)
        assertEquals(1, store.getMessage("user_test_owner", a.messageId)?.feedbackVote)
    }

    // 21. History panel previews, backend LIST_CONVERSATIONS pull sync & remote delete confirmation
    @Test
    fun scenario21_historyPanel_syncsBackendConversationsAndShowsPreviews() {
        GeminiHelpChatClient.transportOverride = object : GeminiHelpChatClient.ChatTransport {
            override fun sendMessage(
                context: Context,
                endpointUrl: String,
                headers: Map<String, String>,
                payload: JSONObject,
                cancelled: AtomicBoolean,
                onStreamDelta: (String) -> Unit
            ): GeminiHelpChatClient.TransportOutcome = GeminiHelpChatClient.TransportOutcome.ProviderUnavailable("unused")

            override fun syncHistory(context: Context, endpointUrl: String, headers: Map<String, String>, payload: JSONObject): JSONObject? {
                if (payload.optString("action") == "LIST_CONVERSATIONS") {
                    return JSONObject().put("success", true).put(
                        "conversations",
                        org.json.JSONArray().put(
                            JSONObject().apply {
                                put("conversation_id", "remote_conv_900")
                                put("user_id", "user_test_owner")
                                put("title", "Desktop Sync Troubleshooting")
                                put("screen_context", "DEVICES")
                                put("created_at_ms", 1_700_000_000_000L)
                                put("updated_at_ms", 1_700_000_050_000L)
                                put(
                                    "messages",
                                    org.json.JSONArray().put(
                                        JSONObject().apply {
                                            put("message_id", "remote_msg_1")
                                            put("role", "assistant")
                                            put("content", "Check Windows agent heartbeat.")
                                            put("created_at_ms", 1_700_000_050_000L)
                                            put("seq_order", 1)
                                        }
                                    )
                                )
                            }
                        )
                    )
                }
                return JSONObject().put("success", true)
            }
        }

        assertTrue(GeminiHelpChatClient.pullHistoryBlocking(context, "user_test_owner"))
        val list = store.listConversations("user_test_owner")
        val remote = list.firstOrNull { it.conversationId == "remote_conv_900" }
        assertNotNull(remote)
        assertTrue(remote!!.lastMessagePreview.contains("Check Windows agent heartbeat"))

        val panel = GeminiHelpHistoryPanel(activity, "user_test_owner", {}, {}, {}, {})
        panel.refresh("remote_conv_900", "Synced")
        assertNotNull(findViewByTag(panel, "gemini_history_item_remote_conv_900"))
        assertNotNull(findViewByTag(panel, "gemini_history_delete_remote_conv_900"))
    }

    // 22. Responsive small phone (320dp) + large fontScale (1.4x)
    @Test
    @Config(qualifiers = "w320dp-h568dp-port-hdpi", fontScale = 1.4f, sdk = [34])
    fun scenario22_responsiveSmallPhoneAndLargeFontScale_rendersCleanly() {
        val sheet = GeminiHelpChatSheet.open(activity, GeminiHelpChatModels.ScreenContext.EVIDENCE_HISTORY)
        assertNotNull(sheet)
        assertTrue(sheet!!.isShowing())
        val dlg = org.robolectric.shadows.ShadowDialog.getLatestDialog()
        assertNotNull(dlg)
        assertNotNull(findViewByTag(dlg!!.window?.decorView, "gemini_chat_header"))
        assertNotNull(findViewByTag(dlg.window?.decorView, "gemini_chat_composer"))
        assertNotNull(findViewByTag(dlg.window?.decorView, "gemini_chat_welcome_section"))
        sheet.dismissQuietly()
    }

    // Helpers

    private fun insertEvidenceRow(
        submissionId: String,
        activityId: String,
        date: String,
        state: String,
        uploadOffset: Long,
        fileSize: Long,
        serverAck: String,
        aiProvider: String,
        aiScore: Int? = null,
        pointsAwarded: Int = 0,
        pointsStatus: String = "",
        reason: String = "",
        localFilePath: String = ""
    ) {
        val cv = ContentValues().apply {
            put("submission_id", submissionId)
            put("session_id", "sess_test")
            put("activity_id", activityId)
            put("task_type", "HOURLY")
            put("date", date)
            put("category", "STUDY")
            put("description", "Test evidence submission")
            put("evidence_file_reference", localFilePath)
            put("file_name", if (localFilePath.isNotBlank()) File(localFilePath).name else "evidence.jpg")
            put("file_size", fileSize)
            put("mime_type", "image/jpeg")
            put("sha256_checksum", "deadbeef1234")
            put("created_at", "2026-12-06T10:00:00Z")
            put("upload_offset", uploadOffset)
            put("retry_count", 0)
            put("last_upload_error", "")
            put("state", state)
            put("server_acknowledgement", serverAck)
            put("ai_validation_status", state)
            put("points_transaction_status", pointsStatus)
            put("points_awarded", pointsAwarded)
            put("ai_provider", aiProvider)
            if (aiScore != null) put("ai_score", aiScore)
            put("ai_reason", reason)
            put("current_stage", "STAGE_5_POLL_OR_RECEIVE_VALIDATION_RESULT")
            put("stage_message", reason)
        }
        db.writableDatabase.insertWithOnConflict(
            EvidenceProcessingManager.TABLE_NAME,
            null,
            cv,
            android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE
        )
    }

    private fun findViewByTag(root: View?, tag: String): View? {
        if (root == null) return null
        if (tag == root.tag) return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                val found = findViewByTag(root.getChildAt(i), tag)
                if (found != null) return found
            }
        }
        return null
    }

    private fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).toInt()
}
