@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject

/**
 * Orchestrates the redesigned StrictRecords Assistant Live Help sheet from modular components:
 * - [GeminiHelpChatHeader] (compact, non-wrapping title, live Online/Connecting/Offline badge, context pill)
 * - Selected Proof Context + 7-stage collapsible breakdown + Explicit Image Consent Gate
 * - [GeminiHelpWelcomeSection] ("How can I help you?" + 7 functional Quick-Action cards)
 * - [GeminiHelpMessageList] (botanical user & Gemini bubbles, lists, links, feedback, typing, retry)
 * - [GeminiHelpSuggestionStrip] + [GeminiHelpComposer] (multiline input, attachment, send progress, draft)
 * - [GeminiHelpHistoryPanel] (backend-synced history, previews, timestamps, new chat, delete confirmation)
 */
class GeminiHelpChatSheet(
    private val hostContext: Context,
    initialScreen: GeminiHelpChatModels.ScreenContext,
    private val selectedSubmissionId: String? = null,
    private val activeActivityId: String? = null,
    private val onNavigateToScreen: ((GeminiHelpChatModels.ScreenContext) -> Unit)? = null,
    private val onMinimizedOrClosed: () -> Unit = {}
) {

    companion object {
        @Volatile
        private var activeSheet: GeminiHelpChatSheet? = null

        fun open(
            context: Context,
            screen: GeminiHelpChatModels.ScreenContext,
            selectedSubmissionId: String? = null,
            activeActivityId: String? = null,
            onNavigateToScreen: ((GeminiHelpChatModels.ScreenContext) -> Unit)? = null,
            onMinimizedOrClosed: () -> Unit = {}
        ): GeminiHelpChatSheet? {
            val policy = GeminiHelpContextBuilder.evaluateStrictSessionPolicy(context)
            if (!policy.allowed) {
                Toast.makeText(context, policy.restrictionReason, Toast.LENGTH_LONG).show()
                return null
            }
            activeSheet?.dismissQuietly()
            return GeminiHelpChatSheet(
                hostContext = context,
                initialScreen = screen,
                selectedSubmissionId = selectedSubmissionId,
                activeActivityId = activeActivityId,
                onNavigateToScreen = onNavigateToScreen,
                onMinimizedOrClosed = onMinimizedOrClosed
            ).also {
                activeSheet = it
                it.show()
            }
        }

        fun dismissIfActiveForRestriction() {
            activeSheet?.let { sheet ->
                val policy = GeminiHelpContextBuilder.evaluateStrictSessionPolicy(sheet.hostContext)
                if (!policy.allowed) {
                    sheet.dismissQuietly()
                }
            }
        }
    }

    private val uiHandler = Handler(Looper.getMainLooper())
    private val store = GeminiHelpChatStore.getInstance(hostContext)
    private val userId = GeminiHelpContextBuilder.activeOwnerId(hostContext)

    private var currentScreen: GeminiHelpChatModels.ScreenContext = initialScreen
    private var currentSubmissionId: String? = selectedSubmissionId
    private var dialog: Dialog? = null
    private var contextPayload: GeminiHelpChatModels.ContextReferencePayload =
        GeminiHelpContextBuilder.buildContext(hostContext, currentScreen, currentSubmissionId, activeActivityId)
    private var conversation: GeminiHelpChatModels.ChatConversation =
        store.getOrCreateConversation(
            context = hostContext,
            userId = userId,
            screen = currentScreen,
            evidenceSubmissionId = currentSubmissionId.orEmpty()
        )
    private var attachmentConsent: GeminiHelpChatModels.EvidenceAttachmentConsent? =
        buildInitialConsent(contextPayload.selectedEvidence)

    private var activeRequestId: String? = null
    private var lastFailedMessageId: String? = null
    private var streamingText: String? = null
    private var connectionState: GeminiHelpChatModels.ConnectionState =
        GeminiHelpChatClient.resolveConnectionState(hostContext)
    private var stageBreakdownExpanded: Boolean = false
    private var showingHistoryPanel: Boolean = false
    private var showingRequestsPanel: Boolean = false
    private var actionInFlightRequestId: String? = null

    // Modular UI Components
    private lateinit var sheetCard: LinearLayout
    private lateinit var headerView: GeminiHelpChatHeader
    private lateinit var proofBannerHost: LinearLayout
    private lateinit var welcomeSection: GeminiHelpWelcomeSection
    private lateinit var messageListView: GeminiHelpMessageList
    private lateinit var historyPanel: GeminiHelpHistoryPanel
    private lateinit var requestHistoryPanel: GeminiHelpRequestHistoryPanel
    private lateinit var suggestionStrip: GeminiHelpSuggestionStrip
    private lateinit var composerView: GeminiHelpComposer

    private fun buildInitialConsent(
        ev: GeminiHelpChatModels.EvidenceContextSummary?
    ): GeminiHelpChatModels.EvidenceAttachmentConsent? =
        ev?.takeIf { it.hasLocalImageFile }?.let { item ->
            GeminiHelpChatModels.EvidenceAttachmentConsent(
                submissionId = item.submissionId,
                fileName = item.localImageFileName,
                sha256Checksum = item.sha256Checksum,
                localFilePath = item.localImagePath,
                consentGranted = false
            )
        }

    fun show() {
        val p = EverydayTropicalTheme.palette(hostContext)
        val screenW = hostContext.resources.displayMetrics.widthPixels
        val isWide = hostContext.resources.configuration.screenWidthDp >= 600

        val outerFrame = FrameLayout(hostContext).apply {
            tag = "gemini_chat_backdrop"
            setBackgroundColor(Color.parseColor(if (p.isLight) "#70071B13" else "#96030B07"))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setOnClickListener { minimize() }
        }

        val maxCardW = dp(620f)
        sheetCard = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            tag = "gemini_chat_sheet_card"
            isClickable = true
            isFocusable = true
            elevation = dpF(16f)
            background = GradientDrawable().apply {
                val topRad = dpF(22f)
                val botRad = dpF(if (isWide) 22f else 0f)
                cornerRadii = floatArrayOf(topRad, topRad, topRad, topRad, botRad, botRad, botRad, botRad)
                setColor(Color.parseColor(p.modal))
                setStroke(dp(1f), Color.parseColor(p.border))
            }
            layoutParams = FrameLayout.LayoutParams(
                if (isWide && screenW > maxCardW) maxCardW else ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                if (isWide) Gravity.CENTER else Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply {
                topMargin = dp(if (isWide) 24f else 18f)
                if (isWide) bottomMargin = dp(24f)
            }
        }

        // 1. Redesigned Header with Separate Gemma / Backend / Windows Service Health
        headerView = GeminiHelpChatHeader(
            context = hostContext,
            onHistoryClick = { toggleHistoryPanel(!showingHistoryPanel) },
            onMinimizeClick = { minimize() },
            onCloseClick = { closeChat() },
            onRequestsClick = { toggleRequestsPanel(!showingRequestsPanel) },
            onHealthStatusClick = { openHealthMatrixDialog() }
        )
        sheetCard.addView(headerView)

        // 2. Selected Proof & Explicit Consent Host
        proofBannerHost = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            tag = "gemini_chat_proof_banner"
            setPadding(dp(14f), 0, dp(14f), 0)
        }
        sheetCard.addView(proofBannerHost)

        // 3. Welcome + Quick Actions + Scrollable Conversation Area
        welcomeSection = GeminiHelpWelcomeSection(
            context = hostContext,
            supportsScreenNavigation = onNavigateToScreen != null,
            onQuickActionSelected = { card -> handleQuickActionCard(card) },
            onOpenScreen = { target ->
                saveCurrentDraft()
                dialog?.dismiss()
                onNavigateToScreen?.invoke(target)
            }
        )
        messageListView = GeminiHelpMessageList(
            context = hostContext,
            welcomeSection = welcomeSection,
            onRetryMessage = { msgId -> retryFailedMessage(msgId) },
            onFeedbackVote = { msgId, vote ->
                store.setMessageFeedback(userId, msgId, vote)
                renderMessages(scrollToEnd = false)
            },
            onActionButtonClick = { msg, act -> handleCardActionButtonClick(msg, act) },
            onConfirmPendingAction = { msg, act, confirmed -> handleConfirmPendingAction(msg, act, confirmed) }
        ).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        sheetCard.addView(messageListView)

        // 4. Unified Backend-Synced History Panel & Request History Panel
        historyPanel = GeminiHelpHistoryPanel(
            context = hostContext,
            userId = userId,
            onBackClick = { toggleHistoryPanel(false) },
            onNewConversationClick = { startNewConversation() },
            onSelectConversation = { chosen -> switchToConversation(chosen) },
            onDeleteConversation = { victim -> deleteConversationConfirmed(victim) }
        )
        sheetCard.addView(historyPanel)

        requestHistoryPanel = GeminiHelpRequestHistoryPanel(
            context = hostContext,
            onBackClick = { toggleRequestsPanel(false) },
            onRefreshClick = { refreshRequestsFromBackend() },
            onAdminDecide = { reqId, dec, pin, reason -> handleAdminRequestDecision(reqId, dec, pin, reason) }
        )
        sheetCard.addView(requestHistoryPanel)

        // 5. Contextual Suggestion Chips + Multiline Composer
        suggestionStrip = GeminiHelpSuggestionStrip(hostContext) { promptText ->
            submitPromptOrTypedText(promptText)
        }
        composerView = GeminiHelpComposer(
            context = hostContext,
            suggestionStrip = suggestionStrip,
            onAttachClick = { openSelectEvidenceForContextDialog() },
            onRemoveAttachmentClick = {
                attachmentConsent = null
                currentSubmissionId = null
                composerView.bindAttachment(null)
                renderProofBanner()
            },
            onSendClick = { text -> submitPromptOrTypedText(text) },
            onDraftChanged = { draft ->
                store.saveDraft(userId, conversation.conversationId, draft)
            },
            onCancelClick = {
                val activeId = activeRequestId
                if (activeId != null) {
                    GeminiHelpChatClient.cancelRequest(activeId)
                    activeRequestId = null
                }
                streamingText = null
                composerView.setSending(false)
                renderMessages(scrollToEnd = false)
                Toast.makeText(hostContext, "Stopped waiting for response.", Toast.LENGTH_SHORT).show()
            }
        )
        sheetCard.addView(composerView)

        // Responsive WindowInsets for gesture/3-button nav + soft keyboard + display cutout
        outerFrame.setOnApplyWindowInsetsListener { _, insets ->
            val topInset: Int
            val navBottom: Int
            val imeBottom: Int
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val sys = insets.getInsets(WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout())
                val nav = insets.getInsets(WindowInsets.Type.navigationBars())
                val ime = insets.getInsets(WindowInsets.Type.ime())
                topInset = sys.top
                navBottom = nav.bottom
                imeBottom = ime.bottom
            } else {
                @Suppress("DEPRECATION")
                topInset = insets.systemWindowInsetTop
                @Suppress("DEPRECATION")
                navBottom = insets.systemWindowInsetBottom
                imeBottom = 0
            }
            val effectiveBottom = maxOf(navBottom, imeBottom)
            val lp = sheetCard.layoutParams as FrameLayout.LayoutParams
            lp.topMargin = topInset + dp(if (isWide) 18f else 8f)
            if (isWide) {
                lp.bottomMargin = effectiveBottom.coerceAtLeast(dp(18f))
                composerView.updateBottomPadding(dp(4f))
            } else {
                composerView.updateBottomPadding(effectiveBottom)
            }
            sheetCard.layoutParams = lp
            if (imeBottom > 0 && !showingHistoryPanel) {
                messageListView.post { messageListView.fullScroll(View.FOCUS_DOWN) }
            }
            insets
        }

        outerFrame.addView(sheetCard)

        val dlg = Dialog(hostContext, android.R.style.Theme_Translucent_NoTitleBar).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setContentView(outerFrame)
            setCancelable(true)
            setCanceledOnTouchOutside(true)
            setOnDismissListener {
                activeRequestId?.let { GeminiHelpChatClient.cancelRequest(it) }
                messageListView.stopAnimations()
                saveCurrentDraft()
                if (activeSheet === this@GeminiHelpChatSheet) {
                    activeSheet = null
                }
                onMinimizedOrClosed()
            }
        }
        dlg.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setSoftInputMode(
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                    WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                setDecorFitsSystemWindows(false)
            }
        }
        dialog = dlg

        refreshHeaderAndSuggestions()
        renderProofBanner()
        composerView.bindAttachment(attachmentConsent)
        restoreDraftIntoInput()
        renderMessages(scrollToEnd = true)
        refreshLiveServiceHealth(forceRefresh = true)

        dlg.show()
        outerFrame.requestApplyInsets()

        sheetCard.translationY = dpF(32f)
        sheetCard.alpha = 0.5f
        sheetCard.animate()
            .translationY(0f)
            .alpha(1f)
            .setDuration(220L)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    fun isShowing(): Boolean = dialog?.isShowing == true

    fun dismissQuietly() {
        runCatching { dialog?.dismiss() }
    }

    private fun minimize() {
        saveCurrentDraft()
        dialog?.dismiss()
    }

    private fun closeChat() {
        saveCurrentDraft()
        dialog?.dismiss()
    }

    private fun toggleHistoryPanel(showHistory: Boolean) {
        showingHistoryPanel = showHistory
        if (showHistory) {
            showingRequestsPanel = false
            requestHistoryPanel.visibility = View.GONE
            saveCurrentDraft()
            proofBannerHost.visibility = View.GONE
            messageListView.visibility = View.GONE
            composerView.visibility = View.GONE
            historyPanel.visibility = View.VISIBLE
            historyPanel.refresh(conversation.conversationId, "Refreshing history…")
            GeminiHelpChatClient.pullHistoryAsync(hostContext, userId) { ok ->
                uiHandler.post {
                    if (isShowing() && showingHistoryPanel) {
                        val label = if (ok) "Synced with StrictRecords backend" else "Showing offline synchronized history"
                        historyPanel.refresh(conversation.conversationId, label)
                    }
                }
            }
        } else {
            historyPanel.visibility = View.GONE
            proofBannerHost.visibility = View.VISIBLE
            messageListView.visibility = View.VISIBLE
            composerView.visibility = View.VISIBLE
        }
    }

    private fun toggleRequestsPanel(showRequests: Boolean) {
        showingRequestsPanel = showRequests
        if (showRequests) {
            showingHistoryPanel = false
            historyPanel.visibility = View.GONE
            saveCurrentDraft()
            proofBannerHost.visibility = View.GONE
            messageListView.visibility = View.GONE
            composerView.visibility = View.GONE
            requestHistoryPanel.visibility = View.VISIBLE
            requestHistoryPanel.refresh(
                GeminiAssistantEngine.listCachedRequests(hostContext),
                "Syncing request history…"
            )
            refreshRequestsFromBackend()
        } else {
            requestHistoryPanel.visibility = View.GONE
            proofBannerHost.visibility = View.VISIBLE
            messageListView.visibility = View.VISIBLE
            composerView.visibility = View.VISIBLE
        }
    }

    private fun refreshRequestsFromBackend() {
        GeminiHelpChatClient.pullRequestsAsync(hostContext) { ok, list ->
            uiHandler.post {
                if (isShowing()) {
                    refreshHeaderAndSuggestions()
                    if (showingRequestsPanel) {
                        val label = if (ok) "Synced across devices" else "Cached request history (backend offline)"
                        requestHistoryPanel.refresh(list, label)
                    }
                }
            }
        }
    }

    private fun handleAdminRequestDecision(
        requestId: String,
        decision: String,
        adminPin: String,
        reason: String
    ) {
        GeminiHelpChatClient.decidePermissionRequestAsync(
            context = hostContext,
            requestId = requestId,
            decision = decision,
            adminPin = adminPin,
            reason = reason
        ) { ok, msg ->
            uiHandler.post {
                Toast.makeText(hostContext, msg, Toast.LENGTH_LONG).show()
                if (ok) {
                    refreshRequestsFromBackend()
                    if (hostContext is MainActivity) {
                        hostContext.refreshUi()
                    }
                }
            }
        }
    }

    private fun startNewConversation() {
        saveCurrentDraft()
        conversation = store.getOrCreateConversation(
            context = hostContext,
            userId = userId,
            screen = currentScreen,
            evidenceSubmissionId = contextPayload.selectedEvidence?.submissionId.orEmpty(),
            forceNew = true
        )
        composerView.showError(null)
        restoreDraftIntoInput()
        toggleHistoryPanel(false)
        renderMessages(scrollToEnd = true)
    }

    private fun switchToConversation(chosen: GeminiHelpChatModels.ChatConversation) {
        saveCurrentDraft()
        conversation = chosen
        currentScreen = chosen.screenContext
        currentSubmissionId = chosen.evidenceSubmissionId.takeIf { it.isNotBlank() }
        store.setLastActiveConversationId(hostContext, userId, chosen.conversationId)
        contextPayload = GeminiHelpContextBuilder.buildContext(
            context = hostContext,
            screen = currentScreen,
            selectedSubmissionId = currentSubmissionId,
            activeActivityId = activeActivityId
        )
        attachmentConsent = buildInitialConsent(contextPayload.selectedEvidence)
        composerView.showError(null)
        refreshHeaderAndSuggestions()
        renderProofBanner()
        restoreDraftIntoInput()
        toggleHistoryPanel(false)
        renderMessages(scrollToEnd = true)
    }

    private fun deleteConversationConfirmed(victim: GeminiHelpChatModels.ChatConversation) {
        store.deleteConversation(userId, victim.conversationId)
        GeminiHelpChatClient.deleteConversationRemoteAsync(hostContext, userId, victim.conversationId)
        if (victim.conversationId == conversation.conversationId) {
            conversation = store.getOrCreateConversation(
                context = hostContext,
                userId = userId,
                screen = currentScreen,
                evidenceSubmissionId = currentSubmissionId.orEmpty(),
                forceNew = true
            )
            restoreDraftIntoInput()
            renderMessages(scrollToEnd = true)
        }
        historyPanel.refresh(conversation.conversationId)
    }

    private fun handleQuickActionCard(card: GeminiHelpChatModels.QuickActionCardModel) {
        val db = StrictRecordsLocalDb.getInstance(hostContext)
        if (card.targetScreen != null) {
            currentScreen = card.targetScreen
        }
        if (card.preferredEvidenceFilter != null) {
            val matched = GeminiHelpContextBuilder.findBestOwnedEvidence(
                context = hostContext,
                db = db,
                activeOwnerId = userId,
                filter = card.preferredEvidenceFilter
            )
            if (matched != null) {
                currentSubmissionId = matched.submissionId
            }
        }
        contextPayload = GeminiHelpContextBuilder.buildContext(
            context = hostContext,
            screen = currentScreen,
            selectedSubmissionId = currentSubmissionId,
            activeActivityId = activeActivityId
        )
        attachmentConsent = buildInitialConsent(contextPayload.selectedEvidence)
        refreshHeaderAndSuggestions()
        renderProofBanner()
        submitPromptOrTypedText(card.promptText, fromQuickPrompt = true)
    }

    private fun refreshHeaderAndSuggestions() {
        connectionState = GeminiHelpChatClient.resolveConnectionState(hostContext)
        headerView.updateHealthSnapshot(ServiceHealthMatrixManager.getLastSnapshot(hostContext))
        headerView.bind(
            screenContext = currentScreen,
            connectionState = connectionState,
            selectedSubmissionId = contextPayload.selectedEvidence?.submissionId
        )
        suggestionStrip.render(contextPayload.suggestedPrompts)
    }

    private fun refreshLiveServiceHealth(forceRefresh: Boolean = true) {
        ServiceHealthMatrixManager.probeAllAsync(hostContext, forceRefresh = forceRefresh) { snap ->
            if (snap.sharedBackend.online) {
                GeminiHelpChatClient.replayPendingOfflineRequestsAsync(hostContext) { count ->
                    if (count > 0) {
                        uiHandler.post {
                            if (isShowing()) refreshRequestsFromBackend()
                        }
                    }
                }
            }
            uiHandler.post {
                if (isShowing()) {
                    headerView.updateHealthSnapshot(snap)
                    refreshHeaderAndSuggestions()
                }
            }
        }
    }

    private fun openHealthMatrixDialog() {
        refreshLiveServiceHealth(forceRefresh = true)
        val snap = ServiceHealthMatrixManager.getLastSnapshot(hostContext)
        val timeFmt = java.text.SimpleDateFormat("hh:mm:ss a", java.util.Locale.US)
        val msg = buildString {
            append("Checked at ${timeFmt.format(java.util.Date(snap.checkedAtMs))} (TTL 35s)\n\n")
            snap.allComponents().forEach { comp ->
                val icon = if (comp.online) "[OK]" else if (comp.status == "PENDING_SYNC") "[SYNC]" else "[OFFLINE]"
                append("$icon ${comp.label}: ${comp.status}\n")
                if (comp.detail.isNotBlank()) append("    ${comp.detail}\n")
            }
            append("\nNote: Shared Backend operates independently of Windows PC connection.")
        }
        AlertDialog.Builder(hostContext)
            .setTitle("Live Service Health")
            .setMessage(msg.trim())
            .setPositiveButton("Refresh Now") { _, _ -> refreshLiveServiceHealth(forceRefresh = true) }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun renderProofBanner() {
        proofBannerHost.removeAllViews()
        val ev = contextPayload.selectedEvidence ?: return
        val p = EverydayTropicalTheme.palette(hostContext)

        val card = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(12f)
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                cornerRadius = dpF(14f)
                setColor(Color.parseColor(p.surfaceSolid))
                setStroke(dp(1f), Color.parseColor(p.borderFocus))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8f) }
        }

        val topRow = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val shortId = if (ev.submissionId.length > 14) "${ev.submissionId.take(10)}…" else ev.submissionId
        topRow.addView(TextView(hostContext).apply {
            text = "${ev.category} (${ev.taskType}) · $shortId"
            textSize = 13f
            typeface = EverydayTropicalTheme.sansBold(hostContext)
            setTextColor(Color.parseColor(p.textPrimary))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        topRow.addView(TextView(hostContext).apply {
            text = if (stageBreakdownExpanded) "Hide 7 Stages ▲" else "7 Stages ▼"
            textSize = 11.5f
            typeface = EverydayTropicalTheme.sansBold(hostContext)
            setTextColor(Color.parseColor(p.accentGold))
            minHeight = dp(36f)
            gravity = Gravity.CENTER
            setPadding(dp(8f), dp(4f), dp(4f), dp(4f))
            setOnClickListener {
                stageBreakdownExpanded = !stageBreakdownExpanded
                renderProofBanner()
            }
        })
        card.addView(topRow)

        val reasonPart = ev.rejectionOrPendingReason.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""
        card.addView(TextView(hostContext).apply {
            text = "Status: ${ev.rawState} · Points: ${ev.pointsAwarded} (${ev.pointsTransactionStatus})$reasonPart"
            textSize = 12f
            typeface = EverydayTropicalTheme.sansRegular(hostContext)
            setTextColor(Color.parseColor(p.textSecondary))
            setPadding(0, dp(3f), 0, 0)
        })

        if (stageBreakdownExpanded) {
            val stagesCol = LinearLayout(hostContext).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(8f), 0, dp(4f))
            }
            ev.sevenStageBreakdown.forEach { st ->
                val icon = when {
                    st.completed -> "✓"
                    st.active -> "●"
                    else -> "○"
                }
                val tint = when {
                    st.completed -> p.green
                    st.active -> p.accentGold
                    else -> p.textDim
                }
                stagesCol.addView(TextView(hostContext).apply {
                    text = "$icon ${st.stageNumber}. ${st.stageTitle}: ${st.detail}"
                    textSize = 11.5f
                    typeface = EverydayTropicalTheme.sansRegular(hostContext)
                    setTextColor(Color.parseColor(tint))
                    setPadding(0, dp(2f), 0, dp(2f))
                })
            }
            card.addView(stagesCol)
        }

        if (ev.hasLocalImageFile) {
            val consentGranted = attachmentConsent?.consentGranted == true
            val consentRow = LinearLayout(hostContext).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                tag = "gemini_chat_image_consent_card"
                setPadding(dp(10f), dp(8f), dp(10f), dp(8f))
                background = GradientDrawable().apply {
                    cornerRadius = dpF(10f)
                    setColor(Color.parseColor(if (consentGranted) p.greenSoft else p.surfaceAlt))
                    setStroke(dp(1f), Color.parseColor(if (consentGranted) p.green else p.border))
                }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(8f) }
            }
            consentRow.addView(TextView(hostContext).apply {
                text = if (consentGranted) {
                    "Image consented for external Gemini analysis (${ev.localImageFileName})"
                } else {
                    "Proof photo kept private on device. Consent required before sending to external Gemini AI."
                }
                textSize = 11.5f
                typeface = EverydayTropicalTheme.sansRegular(hostContext)
                setTextColor(Color.parseColor(p.textPrimary))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    rightMargin = dp(8f)
                }
            })
            consentRow.addView(TextView(hostContext).apply {
                text = if (consentGranted) "Revoke" else "Allow Image"
                textSize = 11.5f
                typeface = EverydayTropicalTheme.sansBold(hostContext)
                tag = "gemini_chat_consent_toggle_btn"
                minHeight = dp(48f)
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor(if (consentGranted) p.error else p.onAccent))
                background = GradientDrawable().apply {
                    cornerRadius = dpF(99f)
                    setColor(Color.parseColor(if (consentGranted) p.errorSoft else p.green))
                }
                setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
                setOnClickListener {
                    if (consentGranted) {
                        attachmentConsent = attachmentConsent?.copy(consentGranted = false, consentRecordedAtMs = 0L)
                        composerView.bindAttachment(attachmentConsent)
                        renderProofBanner()
                    } else {
                        showImageConsentConfirmationDialog(ev)
                    }
                }
            })
            card.addView(consentRow)
        }

        proofBannerHost.addView(card)
    }

    private fun showImageConsentConfirmationDialog(ev: GeminiHelpChatModels.EvidenceContextSummary) {
        val p = EverydayTropicalTheme.palette(hostContext)
        AlertDialog.Builder(hostContext)
            .setTitle("Share Proof Image with External Gemini AI?")
            .setMessage(
                "To inspect the actual photo visually, StrictRecords needs your explicit permission to send " +
                    "\"${ev.localImageFileName}\" (submission ${ev.submissionId.take(12)}) to the external Gemini AI service.\n\n" +
                    "• Other evidence history images are NEVER uploaded automatically.\n" +
                    "• Chat inspection cannot approve, reject, or change points.\n" +
                    "• You can revoke sharing at any time before sending."
            )
            .setPositiveButton("Allow Image Share") { _, _ ->
                attachmentConsent = GeminiHelpChatModels.EvidenceAttachmentConsent(
                    submissionId = ev.submissionId,
                    fileName = ev.localImageFileName,
                    sha256Checksum = ev.sha256Checksum,
                    localFilePath = ev.localImagePath,
                    consentGranted = true,
                    consentRecordedAtMs = System.currentTimeMillis(),
                    pipelineStage = GeminiHelpChatModels.ProofPipelineStage.ATTACHMENT_SELECTED
                )
                composerView.bindAttachment(attachmentConsent)
                renderProofBanner()
                Toast.makeText(hostContext, "Proof image attached for your next message.", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Keep Private", null)
            .show()
            .also { dlg ->
                dlg.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(Color.parseColor(p.green))
            }
    }

    private fun restoreDraftIntoInput() {
        val freshConv = store.getConversation(userId, conversation.conversationId) ?: conversation
        conversation = freshConv
        composerView.setDraftText(freshConv.unsentDraft)
    }

    private fun saveCurrentDraft() {
        if (::composerView.isInitialized) {
            store.saveDraft(userId, conversation.conversationId, composerView.currentText())
        }
    }

    private fun renderMessages(scrollToEnd: Boolean) {
        val msgs = store.listMessages(userId, conversation.conversationId)
        messageListView.render(
            messages = msgs,
            streamingText = streamingText,
            isAwaitingResponse = activeRequestId != null,
            scrollToEnd = scrollToEnd
        )
    }

    private fun submitPromptOrTypedText(rawText: String, fromQuickPrompt: Boolean = false) {
        val policy = GeminiHelpContextBuilder.evaluateStrictSessionPolicy(hostContext)
        if (!policy.allowed) {
            Toast.makeText(hostContext, policy.restrictionReason, Toast.LENGTH_LONG).show()
            dismissQuietly()
            return
        }

        val clean = GeminiHelpChatStore.sanitizeUserInput(rawText)
        if (clean.isBlank()) return

        if (activeRequestId != null) {
            Toast.makeText(hostContext, "Please wait for the current response.", Toast.LENGTH_SHORT).show()
            return
        }

        val rateLimitErr = store.checkAndRecordSendAllowed()
        if (rateLimitErr != null) {
            composerView.showError(rateLimitErr)
            return
        }

        composerView.showError(null)
        contextPayload = GeminiHelpContextBuilder.buildContext(
            context = hostContext,
            screen = currentScreen,
            selectedSubmissionId = contextPayload.selectedEvidence?.submissionId ?: currentSubmissionId,
            activeActivityId = activeActivityId
        )

        val includeImage = attachmentConsent?.consentGranted == true
        val userMsg = store.appendUserMessage(
            userId = userId,
            conversationId = conversation.conversationId,
            content = clean,
            contextReferences = contextPayload.contextReferenceIds,
            hasImageAttachment = includeImage
        )

        if (!fromQuickPrompt) {
            composerView.clearDraftText()
            store.saveDraft(userId, conversation.conversationId, "")
        }

        dispatchUserMessageToBackend(userMsg)
    }

    private fun retryFailedMessage(messageId: String) {
        if (activeRequestId != null) return
        val msg = store.prepareRetryMessage(userId, messageId) ?: return
        composerView.showError(null)
        contextPayload = GeminiHelpContextBuilder.buildContext(
            context = hostContext,
            screen = currentScreen,
            selectedSubmissionId = contextPayload.selectedEvidence?.submissionId ?: currentSubmissionId,
            activeActivityId = activeActivityId
        )
        dispatchUserMessageToBackend(msg)
    }

    private fun dispatchUserMessageToBackend(userMsg: GeminiHelpChatModels.ChatMessage) {
        streamingText = null
        lastFailedMessageId = null
        headerView.updateConnectionStatus(GeminiHelpChatModels.ConnectionState.STREAMING)
        composerView.setSending(true)
        val history = store.listMessages(userId, conversation.conversationId)

        lateinit var dispatchedReqId: String
        dispatchedReqId = GeminiHelpChatClient.sendChatMessageAsync(
            context = hostContext,
            conversation = conversation,
            userMessage = userMsg,
            recentHistory = history,
            chatContext = contextPayload,
            imageConsent = attachmentConsent,
            onPipelineStage = { stage, detail, updatedAttachment ->
                uiHandler.post {
                    if (!isShowing()) return@post
                    if (updatedAttachment != null) attachmentConsent = updatedAttachment
                    composerView.updatePipelineStage(stage, detail, updatedAttachment)
                }
            },
            onStreamChunk = { partialText ->
                uiHandler.post {
                    if (!isShowing()) return@post
                    streamingText = partialText
                    renderMessages(scrollToEnd = true)
                }
            },
            onComplete = { outcome ->
                uiHandler.post {
                    if (activeRequestId == dispatchedReqId) {
                        activeRequestId = null
                    }
                    streamingText = null
                    composerView.setSending(false)
                    when (outcome) {
                        is GeminiHelpChatClient.TransportOutcome.Success -> {
                            store.markMessageSent(userId, userMsg.messageId)
                            outcome.actionCard?.let { card ->
                                if (card.requestId.isNotBlank()) {
                                    GeminiAssistantEngine.upsertRequestRecord(
                                        hostContext,
                                        GeminiHelpChatModels.AssistantRequestRecord(
                                            requestId = card.requestId,
                                            userId = userId,
                                            intentCategory = outcome.intentCategory,
                                            actionType = card.actions.firstOrNull { it.actionType != "NAVIGATE" }?.actionType ?: card.cardType,
                                            requestedTarget = card.target,
                                            requestedDurationMinutes = null,
                                            packageId = "",
                                            explanation = userMsg.content,
                                            policyResult = card.policyResult,
                                            approvalStatus = card.approvalStatus,
                                            decisionReason = outcome.replyText,
                                            idempotencyKey = "",
                                            transactionId = card.transactionId,
                                            purchaseId = "",
                                            createdAtMs = outcome.responseTimestampMs,
                                            updatedAtMs = outcome.responseTimestampMs,
                                            expiresAtMs = null
                                        )
                                    )
                                }
                            }
                            store.saveAssistantResponse(
                                userId = userId,
                                conversationId = conversation.conversationId,
                                requestId = userMsg.requestId,
                                content = outcome.replyText,
                                provider = outcome.provider,
                                model = outcome.model,
                                responseAtMs = outcome.responseTimestampMs,
                                tokenUsage = outcome.tokenUsage,
                                contextReferences = contextPayload.contextReferenceIds,
                                actionCard = outcome.actionCard
                            )
                            refreshHeaderAndSuggestions()
                            refreshLiveServiceHealth(forceRefresh = true)
                            if (outcome.approvalStatus in setOf(
                                    GeminiHelpChatModels.ActionStatus.ACTIVATED,
                                    GeminiHelpChatModels.ActionStatus.APPROVED,
                                    GeminiHelpChatModels.ActionStatus.PURCHASE_SUCCESSFUL
                                )
                            ) {
                                (hostContext as? MainActivity)?.refreshUi()
                            }
                            composerView.showError(null)
                            if (attachmentConsent != null) {
                                attachmentConsent = null
                                composerView.bindAttachment(null)
                                renderProofBanner()
                            }
                            val updatedMsgs = store.listMessages(userId, conversation.conversationId)
                            GeminiHelpChatClient.syncConversationAsync(hostContext, conversation, updatedMsgs)
                        }

                        is GeminiHelpChatClient.TransportOutcome.ProviderUnavailable,
                        is GeminiHelpChatClient.TransportOutcome.NetworkError -> {
                            val errText = when (outcome) {
                                is GeminiHelpChatClient.TransportOutcome.ProviderUnavailable -> outcome.message
                                is GeminiHelpChatClient.TransportOutcome.NetworkError -> outcome.message
                                else -> ""
                            }
                            val cls = GeminiAssistantEngine.classifyIntent(userMsg.content)
                            if (cls.category != GeminiHelpChatModels.IntentCategory.GENERAL_HELP) {
                                val (fallbackReply, fallbackCard) = GeminiAssistantEngine.buildOfflineFallbackEvaluation(
                                    hostContext,
                                    userMsg.content,
                                    contextPayload
                                )
                                store.markMessageSent(userId, userMsg.messageId)
                                store.saveAssistantResponse(
                                    userId = userId,
                                    conversationId = conversation.conversationId,
                                    requestId = userMsg.requestId,
                                    content = fallbackReply.ifBlank { errText },
                                    provider = "strictrecords_local_policy",
                                    model = "cached-rules-preview",
                                    responseAtMs = System.currentTimeMillis(),
                                    tokenUsage = null,
                                    contextReferences = contextPayload.contextReferenceIds,
                                    actionCard = fallbackCard
                                )
                                headerView.updateConnectionStatus(
                                    if (outcome is GeminiHelpChatClient.TransportOutcome.NetworkError)
                                        GeminiHelpChatModels.ConnectionState.OFFLINE
                                    else GeminiHelpChatModels.ConnectionState.PROVIDER_UNAVAILABLE
                                )
                            } else {
                                store.markMessageFailed(userId, userMsg.messageId, errText)
                                lastFailedMessageId = userMsg.messageId
                                headerView.updateConnectionStatus(
                                    if (outcome is GeminiHelpChatClient.TransportOutcome.NetworkError)
                                        GeminiHelpChatModels.ConnectionState.OFFLINE
                                    else GeminiHelpChatModels.ConnectionState.PROVIDER_UNAVAILABLE
                                )
                                composerView.showError(errText) { retryFailedMessage(userMsg.messageId) }
                            }
                        }

                        is GeminiHelpChatClient.TransportOutcome.AuthError -> {
                            store.markMessageFailed(userId, userMsg.messageId, outcome.message)
                            lastFailedMessageId = userMsg.messageId
                            headerView.updateConnectionStatus(GeminiHelpChatModels.ConnectionState.SIGN_IN_REQUIRED)
                            composerView.showError(outcome.message) { retryFailedMessage(userMsg.messageId) }
                        }
                    }
                    if (isShowing()) {
                        renderMessages(scrollToEnd = true)
                    }
                }
            }
        )
        activeRequestId = dispatchedReqId
        renderMessages(scrollToEnd = true)
    }

    private fun openSelectEvidenceForContextDialog() {
        val options = arrayOf(
            "Pick Proof Photo / Screenshot (Gallery or Files)",
            "Attach Recent Proof Record"
        )
        AlertDialog.Builder(hostContext)
            .setTitle("Attach Proof Image")
            .setItems(options) { _, which ->
                if (which == 0) {
                    launchGalleryAttachmentPicker()
                } else {
                    openOwnedProofRecordPicker()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun launchGalleryAttachmentPicker() {
        val act = hostContext as? MainActivity
        if (act == null) {
            Toast.makeText(hostContext, "Photo picker is only available from main activity.", Toast.LENGTH_SHORT).show()
            return
        }
        act.pickAssistantAttachmentImage { uri ->
            if (uri == null) return@pickAssistantAttachmentImage
            try {
                val resolver = hostContext.contentResolver
                val mime = resolver.getType(uri) ?: "image/jpeg"
                val bytes = resolver.openInputStream(uri)?.use { it.readBytes() }
                if (bytes == null || bytes.isEmpty()) {
                    Toast.makeText(hostContext, "Could not read selected image.", Toast.LENGTH_SHORT).show()
                    return@pickAssistantAttachmentImage
                }
                val dir = java.io.File(hostContext.filesDir, "chat_attachments").apply { mkdirs() }
                val ext = if (mime.contains("png", ignoreCase = true)) "png" else "jpg"
                val nowMs = System.currentTimeMillis()
                val outFile = java.io.File(dir, "att_${nowMs}.$ext")
                outFile.writeBytes(bytes)
                val sha = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(bytes).joinToString("") { "%02x".format(it) }
                val draft = GeminiHelpChatModels.EvidenceAttachmentConsent(
                    submissionId = "att_$nowMs",
                    fileName = outFile.name,
                    sha256Checksum = sha,
                    localFilePath = outFile.absolutePath,
                    consentGranted = true,
                    consentRecordedAtMs = nowMs,
                    mimeType = mime,
                    byteSize = bytes.size.toLong(),
                    sourceType = "GALLERY",
                    pipelineStage = GeminiHelpChatModels.ProofPipelineStage.ATTACHMENT_SELECTED
                )
                attachmentConsent = draft
                composerView.bindAttachment(draft)
                renderProofBanner()
            } catch (exc: Exception) {
                Toast.makeText(hostContext, "Attachment error: ${exc.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun openOwnedProofRecordPicker() {
        val db = StrictRecordsLocalDb.getInstance(hostContext)
        val records = GeminiHelpContextBuilder.listOwnedEvidenceRecords(hostContext, db, userId, limit = 10)
        if (records.isEmpty()) {
            Toast.makeText(hostContext, "No recent evidence records found on this device.", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = records.map { r ->
            val shortId = if (r.submissionId.length > 10) r.submissionId.take(10) + "…" else r.submissionId
            "${r.category} · ${r.state} ($shortId)"
        }.toTypedArray()

        AlertDialog.Builder(hostContext)
            .setTitle("Select Recent Proof Record")
            .setItems(labels) { _, idx ->
                val chosen = records[idx]
                currentSubmissionId = chosen.submissionId
                contextPayload = GeminiHelpContextBuilder.buildContext(
                    context = hostContext,
                    screen = currentScreen,
                    selectedSubmissionId = chosen.submissionId,
                    activeActivityId = chosen.activityId
                )
                attachmentConsent = buildInitialConsent(contextPayload.selectedEvidence)
                composerView.bindAttachment(attachmentConsent)
                refreshHeaderAndSuggestions()
                renderProofBanner()
                Toast.makeText(
                    hostContext,
                    "Attached proof record (grant image consent to upload & analyze photo).",
                    Toast.LENGTH_SHORT
                ).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun handleCardActionButtonClick(
        msg: GeminiHelpChatModels.ChatMessage,
        action: GeminiHelpChatModels.ActionButtonSpec
    ) {
        val card = msg.actionCard ?: return
        if (action.actionType == "NAVIGATE") {
            val target = action.targetScreen ?: return
            saveCurrentDraft()
            dialog?.dismiss()
            onNavigateToScreen?.invoke(target)
            return
        }
        if (actionInFlightRequestId != null) {
            Toast.makeText(hostContext, "Processing previous request…", Toast.LENGTH_SHORT).show()
            return
        }
        if (action.requiresConfirmation) {
            val updatedCard = card.copy(
                approvalStatus = GeminiHelpChatModels.ActionStatus.AWAITING_CONFIRMATION,
                statusBadge = "Confirm Action",
                pendingConfirmationActionId = action.actionId
            )
            store.updateMessageActionCard(userId, msg.messageId, updatedCard)
            renderMessages(scrollToEnd = true)
            return
        }
        handleConfirmPendingAction(msg, action, confirmed = true)
    }

    private fun handleConfirmPendingAction(
        msg: GeminiHelpChatModels.ChatMessage,
        action: GeminiHelpChatModels.ActionButtonSpec,
        confirmed: Boolean
    ) {
        val card = msg.actionCard ?: return
        if (!confirmed) {
            val cancelledCard = card.copy(
                approvalStatus = GeminiHelpChatModels.ActionStatus.CANCELLED,
                statusBadge = "Cancelled",
                pendingConfirmationActionId = null,
                rows = card.rows.filterNot { it.label == "Result" } +
                    GeminiHelpChatModels.ActionMetricRow("Result", "Cancelled by user. No Coins or modes changed.")
            )
            store.updateMessageActionCard(userId, msg.messageId, cancelledCard)
            GeminiHelpChatClient.cancelActionAsync(hostContext, card.requestId) { _, _ ->
                uiHandler.post { refreshRequestsFromBackend() }
            }
            if (isShowing()) renderMessages(scrollToEnd = true)
            return
        }

        if (actionInFlightRequestId == card.requestId) return
        actionInFlightRequestId = card.requestId
        val payloadObj = runCatching { JSONObject(action.payloadJson) }.getOrDefault(JSONObject())
        val idemKey = "ga_exec_${card.requestId}_${action.actionId}"

        val processingCard = card.copy(
            statusBadge = "Processing…",
            pendingConfirmationActionId = null
        )
        store.updateMessageActionCard(userId, msg.messageId, processingCard)
        renderMessages(scrollToEnd = false)

        contextPayload = GeminiHelpContextBuilder.buildContext(
            context = hostContext,
            screen = currentScreen,
            selectedSubmissionId = contextPayload.selectedEvidence?.submissionId ?: currentSubmissionId,
            activeActivityId = activeActivityId
        )

        GeminiHelpChatClient.executeConfirmedActionAsync(
            context = hostContext,
            userId = userId,
            requestId = card.requestId,
            actionType = action.actionType,
            actionPayload = payloadObj,
            idempotencyKey = idemKey,
            chatContext = contextPayload
        ) { ok, replyText, respJson ->
            uiHandler.post {
                actionInFlightRequestId = null
                val finalStatus = respJson?.optString("approval_status")?.takeIf { it.isNotBlank() }
                    ?.let { GeminiHelpChatModels.ActionStatus.fromWire(it) }
                    ?: if (ok) {
                        when (action.actionType) {
                            "MARKETPLACE_PURCHASE" -> GeminiHelpChatModels.ActionStatus.PURCHASE_SUCCESSFUL
                            "TEMPORARY_PERMISSION_REQUEST" -> GeminiHelpChatModels.ActionStatus.AWAITING_APPROVAL
                            else -> GeminiHelpChatModels.ActionStatus.ACTIVATED
                        }
                    } else if (respJson == null) {
                        if (payloadObj.optString("local_file_path").isNotBlank()) {
                            GeminiHelpChatModels.ActionStatus.PENDING_SYNC
                        } else {
                            GeminiHelpChatModels.ActionStatus.BACKEND_UNAVAILABLE
                        }
                    } else if (action.actionType == "MARKETPLACE_PURCHASE") {
                        GeminiHelpChatModels.ActionStatus.PURCHASE_FAILED
                    } else {
                        GeminiHelpChatModels.ActionStatus.DENIED
                    }

                val txId = respJson?.optString("transaction_id").orEmpty()
                val newWalletCoins = respJson?.optJSONObject("wallet")?.optInt("available_coins", -1) ?: -1
                val updatedRows = card.rows.toMutableList().apply {
                    removeAll { it.label == "Result" || it.label == "Transaction ID" }
                    if (respJson != null) {
                        removeAll { it.label == "Schedule / Ledger" || it.label == "Sync Status" }
                    }
                    add(GeminiHelpChatModels.ActionMetricRow("Result", replyText))
                    if (newWalletCoins >= 0) {
                        val idx = indexOfFirst { it.label == "Available Coins" }
                        if (idx >= 0) set(idx, GeminiHelpChatModels.ActionMetricRow("Available Coins", "$newWalletCoins Coins"))
                    }
                    if (txId.isNotBlank()) add(GeminiHelpChatModels.ActionMetricRow("Transaction ID", txId))
                }
                val updatedActions = if (respJson != null && finalStatus !in setOf(
                        GeminiHelpChatModels.ActionStatus.BACKEND_UNAVAILABLE,
                        GeminiHelpChatModels.ActionStatus.PENDING_SYNC,
                        GeminiHelpChatModels.ActionStatus.PURCHASE_FAILED
                    )
                ) {
                    card.actions.filter { it.actionType == "NAVIGATE" }
                } else {
                    card.actions
                }
                val doneCard = card.copy(
                    approvalStatus = finalStatus,
                    statusBadge = finalStatus.displayLabel,
                    backendStatus = if (respJson != null) "ONLINE_EXECUTED" else card.backendStatus,
                    transactionId = txId.ifBlank { card.transactionId },
                    pendingConfirmationActionId = null,
                    rows = updatedRows,
                    actions = updatedActions
                )
                store.updateMessageActionCard(userId, msg.messageId, doneCard, replyText)
                if (ok && hostContext is MainActivity) {
                    hostContext.refreshUi()
                }
                if (isShowing()) {
                    refreshHeaderAndSuggestions()
                    refreshLiveServiceHealth(forceRefresh = true)
                    renderMessages(scrollToEnd = true)
                }
            }
        }
    }

    private fun dpF(value: Float): Float = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        value,
        hostContext.resources.displayMetrics
    )

    private fun dp(value: Float): Int = dpF(value).toInt().coerceAtLeast(1)
}
