@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.method.LinkMovementMethod
import android.text.style.StyleSpan
import android.text.util.Linkify
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Scrollable conversation area for StrictRecords Assistant.
 *
 * Features:
 * - Right-aligned user bubbles (botanical green fill, delivery state, timestamp, error/retry bar).
 * - Left-aligned Gemini bubbles paired with assistant orb (dark forest green / light sage surface,
 *   structured bullet/numbered-list/bold formatting, clickable links, preserved line breaks, and
 *   optional persisted helpful/needs-work feedback buttons).
 * - Real typing indicator and streaming response preview.
 * - Safe scrolling that respects composer height and avoids hiding the latest message.
 */
class GeminiHelpMessageList(
    context: Context,
    private val welcomeSection: GeminiHelpWelcomeSection,
    private val onRetryMessage: (messageId: String) -> Unit,
    private val onFeedbackVote: (messageId: String, vote: Int) -> Unit,
    private val onActionButtonClick: (msg: GeminiHelpChatModels.ChatMessage, action: GeminiHelpChatModels.ActionButtonSpec) -> Unit = { _, _ -> },
    private val onConfirmPendingAction: (msg: GeminiHelpChatModels.ChatMessage, action: GeminiHelpChatModels.ActionButtonSpec, confirmed: Boolean) -> Unit = { _, _, _ -> }
) : ScrollView(context) {

    private val container: LinearLayout
    private var typingAnimator: ValueAnimator? = null

    init {
        tag = "gemini_chat_messages_scroll"
        isFillViewport = true
        overScrollMode = OVER_SCROLL_IF_CONTENT_SCROLLS

        container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            tag = "gemini_chat_messages_list"
            setPadding(dp(14f), dp(12f), dp(14f), dp(14f))
        }
        addView(container, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    fun stopAnimations() {
        typingAnimator?.cancel()
        typingAnimator = null
    }

    fun render(
        messages: List<GeminiHelpChatModels.ChatMessage>,
        streamingText: String?,
        isAwaitingResponse: Boolean,
        scrollToEnd: Boolean
    ) {
        stopAnimations()
        container.removeAllViews()
        val p = EverydayTropicalTheme.palette(context)

        if (messages.isEmpty() && streamingText == null && !isAwaitingResponse) {
            welcomeSection.render()
            container.addView(welcomeSection)
        } else {
            messages.forEach { msg ->
                container.addView(buildMessageRow(p, msg))
            }

            if (!streamingText.isNullOrBlank()) {
                container.addView(
                    buildMessageRow(
                        p = p,
                        msg = GeminiHelpChatModels.ChatMessage(
                            messageId = "streaming_preview",
                            conversationId = "",
                            userId = "",
                            role = GeminiHelpChatModels.MessageRole.ASSISTANT,
                            content = streamingText,
                            createdAtMs = System.currentTimeMillis(),
                            sendingState = GeminiHelpChatModels.SendingState.STREAMING,
                            provider = "gemini"
                        )
                    )
                )
            } else if (isAwaitingResponse) {
                container.addView(buildTypingIndicator(p))
            }
        }

        if (scrollToEnd) {
            post { fullScroll(FOCUS_DOWN) }
        }
    }

    private fun buildMessageRow(
        p: EverydayTropicalTheme.TropicalPalette,
        msg: GeminiHelpChatModels.ChatMessage
    ): View {
        val isUser = msg.role == GeminiHelpChatModels.MessageRole.USER
        val outer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = if (isUser) Gravity.END else Gravity.START
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(12f)
            }
        }

        val maxBubbleW = (resources.displayMetrics.widthPixels * 0.78f).toInt()
            .coerceAtMost(dp(440f))
            .coerceAtLeast(dp(200f))

        if (isUser) {
            val bubble = buildBubbleContainer(p, msg, isUser = true, maxBubbleW = maxBubbleW)
            outer.addView(bubble)

            if (msg.sendingState == GeminiHelpChatModels.SendingState.FAILED) {
                outer.addView(buildErrorRetryBanner(p, msg, maxBubbleW))
            }
        } else {
            // Left-aligned row with Gemini assistant orb beside bubble
            val assistantRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.TOP
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            val avatarOrb = FrameLayout(context).apply {
                background = GradientDrawable(
                    GradientDrawable.Orientation.TL_BR,
                    intArrayOf(
                        Color.parseColor(if (p.isLight) "#4964DC" else "#566FE0"),
                        Color.parseColor(if (p.isLight) "#6D54C9" else "#7B61D6")
                    )
                ).apply {
                    shape = GradientDrawable.OVAL
                    setStroke(dp(1f), Color.parseColor(p.accentGold))
                }
                layoutParams = LinearLayout.LayoutParams(dp(28f), dp(28f)).apply {
                    rightMargin = dp(8f)
                    topMargin = dp(2f)
                }
                addView(GeminiFloatingHelpButton.GeminiSparkleGlyphView(context).apply {
                    layoutParams = FrameLayout.LayoutParams(dp(16f), dp(16f), Gravity.CENTER)
                })
            }
            assistantRow.addView(avatarOrb)
            assistantRow.addView(buildBubbleContainer(p, msg, isUser = false, maxBubbleW = maxBubbleW - dp(36f)))
            outer.addView(assistantRow)
        }

        return outer
    }

    private fun buildBubbleContainer(
        p: EverydayTropicalTheme.TropicalPalette,
        msg: GeminiHelpChatModels.ChatMessage,
        isUser: Boolean,
        maxBubbleW: Int
    ): LinearLayout {
        val r = dpF(16f)
        val tailR = dpF(4f)
        val bubble = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            tag = if (isUser) "gemini_msg_user_${msg.messageId}" else "gemini_msg_assistant_${msg.messageId}"
            setPadding(dp(14f), dp(11f), dp(14f), dp(10f))
            background = GradientDrawable().apply {
                cornerRadii = if (isUser) {
                    floatArrayOf(r, r, r, r, tailR, tailR, r, r)
                } else {
                    floatArrayOf(tailR, tailR, r, r, r, r, r, r)
                }
                if (isUser) {
                    setColor(Color.parseColor(if (p.isLight) "#244735" else "#1D4430"))
                    setStroke(dp(1f), Color.parseColor(if (p.isLight) "#244735" else "#35664B"))
                } else {
                    setColor(Color.parseColor(if (p.isLight) "#F9FBF7" else "#102B20"))
                    setStroke(dp(1f), Color.parseColor(p.border))
                }
            }
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }

        if (isUser && msg.hasImageAttachment) {
            bubble.addView(TextView(context).apply {
                text = "Consented proof image attached"
                textSize = 11f
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(if (p.isLight) "#DCE8D9" else p.green))
                setPadding(0, 0, 0, dp(4f))
            })
        }

        val bodyTv = TextView(context).apply {
            text = if (isUser) msg.content else formatStructuredReply(msg.content)
            textSize = 14.5f
            maxWidth = maxBubbleW
            maxLines = Int.MAX_VALUE
            isSingleLine = false
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(if (isUser) "#F5FAF6" else p.textPrimary))
            setLinkTextColor(Color.parseColor(if (p.isLight) "#2D5BE3" else "#9AB1FF"))
            setLineSpacing(dpF(3f), 1.18f)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            if (!isUser) {
                autoLinkMask = Linkify.WEB_URLS
                linksClickable = true
                movementMethod = LinkMovementMethod.getInstance()
            }
        }
        bubble.addView(bodyTv)

        if (!isUser && msg.actionCard != null) {
            bubble.addView(buildActionCardView(p, msg, msg.actionCard, maxBubbleW))
        }

        // Footer row: timestamp + delivery status + optional feedback controls
        val footer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6f)
            }
        }

        val timeText = SimpleDateFormat("h:mm a", Locale.US).format(Date(msg.createdAtMs))
        val statusText = when (msg.sendingState) {
            GeminiHelpChatModels.SendingState.SENDING -> " · Sending…"
            GeminiHelpChatModels.SendingState.STREAMING -> " · Streaming…"
            GeminiHelpChatModels.SendingState.FAILED -> " · Failed"
            GeminiHelpChatModels.SendingState.SENT -> when {
                isUser -> " · Sent"
                msg.provider == "on_device_gemma_4_e2b" -> " · Local Gemma"
                msg.provider == "lm_studio_local" -> " · Gemma PC"
                else -> ""
            }
        }
        footer.addView(TextView(context).apply {
            text = "$timeText$statusText"
            textSize = 11f
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(if (isUser) "#C5D8CB" else p.textDim))
        })

        if (!isUser && msg.sendingState == GeminiHelpChatModels.SendingState.SENT && msg.messageId != "streaming_preview") {
            footer.addView(buildFeedbackBtn(p, msg, 1, "Helpful"))
            footer.addView(buildFeedbackBtn(p, msg, -1, "Unclear"))
        }

        bubble.addView(footer)
        return bubble
    }

    private fun buildFeedbackBtn(
        p: EverydayTropicalTheme.TropicalPalette,
        msg: GeminiHelpChatModels.ChatMessage,
        targetVote: Int,
        label: String
    ): TextView {
        val selected = msg.feedbackVote == targetVote
        return TextView(context).apply {
            text = label
            textSize = 10.5f
            tag = "gemini_msg_feedback_${msg.messageId}_$targetVote"
            typeface = if (selected) EverydayTropicalTheme.sansBold(context) else EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(if (selected) p.accentGold else p.textDim))
            setPadding(dp(10f), dp(4f), dp(4f), dp(4f))
            minHeight = dp(28f)
            gravity = Gravity.CENTER_VERTICAL
            setOnClickListener {
                val nextVote = if (selected) 0 else targetVote
                onFeedbackVote(msg.messageId, nextVote)
            }
        }
    }

    private fun buildErrorRetryBanner(
        p: EverydayTropicalTheme.TropicalPalette,
        msg: GeminiHelpChatModels.ChatMessage,
        maxBubbleW: Int
    ): LinearLayout {
        val errCard = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            tag = "gemini_chat_error_banner"
            setPadding(dp(12f), dp(8f), dp(10f), dp(8f))
            background = GradientDrawable().apply {
                cornerRadius = dpF(12f)
                setColor(Color.parseColor(p.errorSoft))
                setStroke(dp(1f), Color.parseColor(p.error))
            }
            layoutParams = LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6f)
            }
        }
        errCard.addView(TextView(context).apply {
            text = msg.errorMessage.ifBlank { "Unable to reach Gemini Live Help." }
            textSize = 12f
            maxWidth = (maxBubbleW * 0.72f).toInt()
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(p.error))
            layoutParams = LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                rightMargin = dp(8f)
            }
        })
        errCard.addView(TextView(context).apply {
            text = "Retry"
            textSize = 12f
            typeface = EverydayTropicalTheme.sansBold(context)
            tag = "gemini_chat_retry_btn"
            minHeight = dp(48f)
            minWidth = dp(56f)
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                cornerRadius = dpF(99f)
                setColor(Color.parseColor(p.error))
            }
            setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
            setOnClickListener { onRetryMessage(msg.messageId) }
        })
        return errCard
    }

    private fun buildActionCardView(
        p: EverydayTropicalTheme.TropicalPalette,
        msg: GeminiHelpChatModels.ChatMessage,
        card: GeminiHelpChatModels.ActionCardModel,
        maxBubbleW: Int
    ): LinearLayout {
        val (badgeFg, badgeBg) = when (card.approvalStatus) {
            GeminiHelpChatModels.ActionStatus.APPROVED,
            GeminiHelpChatModels.ActionStatus.ACTIVATED,
            GeminiHelpChatModels.ActionStatus.PURCHASE_SUCCESSFUL -> p.green to p.greenSoft
            GeminiHelpChatModels.ActionStatus.DENIED,
            GeminiHelpChatModels.ActionStatus.REJECTED,
            GeminiHelpChatModels.ActionStatus.BACKEND_UNAVAILABLE,
            GeminiHelpChatModels.ActionStatus.PURCHASE_FAILED,
            GeminiHelpChatModels.ActionStatus.EXPIRED -> p.error to p.errorSoft
            GeminiHelpChatModels.ActionStatus.AWAITING_APPROVAL,
            GeminiHelpChatModels.ActionStatus.REQUEST_SUBMITTED,
            GeminiHelpChatModels.ActionStatus.PENDING_SYNC,
            GeminiHelpChatModels.ActionStatus.PENDING_VALIDATION,
            GeminiHelpChatModels.ActionStatus.PENDING_REVIEW,
            GeminiHelpChatModels.ActionStatus.NEEDS_REVIEW,
            GeminiHelpChatModels.ActionStatus.NEEDS_INFO,
            GeminiHelpChatModels.ActionStatus.NEEDS_CLARIFICATION,
            GeminiHelpChatModels.ActionStatus.AWAITING_CONFIRMATION -> p.amber to p.amberSoft
            else -> if (card.policyResult == "ELIGIBLE") (p.green to p.greenSoft) else (p.textSecondary to p.surfaceAlt)
        }

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            tag = "gemini_action_card_${card.requestId}"
            setPadding(dp(12f), dp(11f), dp(12f), dp(11f))
            background = GradientDrawable().apply {
                cornerRadius = dpF(14f)
                setColor(Color.parseColor(p.surfaceSolid))
                setStroke(dp(1f), Color.parseColor(p.borderFocus))
            }
            layoutParams = LinearLayout.LayoutParams(maxBubbleW, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10f)
            }
        }

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(6f)
            }
        }
        headerRow.addView(TextView(context).apply {
            text = card.title
            textSize = 12f
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(p.textPrimary))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(6f) }
        })
        headerRow.addView(TextView(context).apply {
            text = card.statusBadge
            tag = "gemini_action_card_status_${card.requestId}"
            textSize = 10.5f
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(badgeFg))
            background = GradientDrawable().apply {
                cornerRadius = dpF(99f)
                setColor(Color.parseColor(badgeBg))
            }
            setPadding(dp(8f), dp(3f), dp(8f), dp(3f))
        })
        container.addView(headerRow)

        container.addView(View(context).apply {
            setBackgroundColor(Color.parseColor(p.border))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1f)).apply { bottomMargin = dp(6f) }
        })

        card.rows.forEach { r ->
            val isIdValue = r.label.contains("id", ignoreCase = true) ||
                r.label.contains("transaction", ignoreCase = true) ||
                r.label.contains("audit", ignoreCase = true) ||
                r.value.startsWith("ghreq_") || r.value.startsWith("ev_") || r.value.startsWith("tx_")
            val rowLine = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(5f)
                }
            }
            rowLine.addView(TextView(context).apply {
                text = r.label
                textSize = 11.5f
                typeface = EverydayTropicalTheme.sansRegular(context)
                setTextColor(Color.parseColor(p.textSecondary))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.88f).apply { rightMargin = dp(8f) }
            })
            rowLine.addView(TextView(context).apply {
                text = r.value
                textSize = if (isIdValue) 11f else 11.5f
                typeface = if (isIdValue) EverydayTropicalTheme.monoRegular(context) else EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(p.textPrimary))
                gravity = Gravity.END
                if (isIdValue) {
                    maxLines = 1
                    isSingleLine = true
                    ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
                }
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.42f)
            })
            container.addView(rowLine)
        }

        val pendingAction = card.pendingConfirmationActionId?.let { pid ->
            card.actions.firstOrNull { it.actionId == pid }
        }
        val isTerminal = card.approvalStatus in setOf(
            GeminiHelpChatModels.ActionStatus.PURCHASE_SUCCESSFUL,
            GeminiHelpChatModels.ActionStatus.ACTIVATED,
            GeminiHelpChatModels.ActionStatus.APPROVED,
            GeminiHelpChatModels.ActionStatus.AWAITING_APPROVAL,
            GeminiHelpChatModels.ActionStatus.CANCELLED
        )

        if (pendingAction != null && !isTerminal) {
            val confirmBox = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                tag = "gemini_action_confirm_box_${card.requestId}"
                setPadding(dp(10f), dp(9f), dp(10f), dp(9f))
                background = GradientDrawable().apply {
                    cornerRadius = dpF(10f)
                    setColor(Color.parseColor(p.amberSoft))
                    setStroke(dp(1f), Color.parseColor(p.amber))
                }
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(8f)
                }
            }
            confirmBox.addView(TextView(context).apply {
                text = pendingAction.confirmationText.ifBlank { "Confirm ${pendingAction.label}?" }
                textSize = 12f
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(p.textPrimary))
                setLineSpacing(dpF(2f), 1.12f)
            })
            val btnRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(8f)
                }
            }
            btnRow.addView(buildCardActionPill(
                label = "Confirm",
                tagName = "gemini_action_confirm_yes_${card.requestId}",
                fgHex = p.onAccent,
                bgHex = p.green,
                strokeHex = p.green,
                weight = 1f
            ) { onConfirmPendingAction(msg, pendingAction, true) })
            btnRow.addView(View(context).apply { layoutParams = LinearLayout.LayoutParams(dp(8f), 1) })
            btnRow.addView(buildCardActionPill(
                label = "Cancel",
                tagName = "gemini_action_confirm_no_${card.requestId}",
                fgHex = p.textPrimary,
                bgHex = p.surfaceAlt,
                strokeHex = p.border,
                weight = 1f
            ) { onConfirmPendingAction(msg, pendingAction, false) })
            confirmBox.addView(btnRow)
            container.addView(confirmBox)
        } else if (card.actions.isNotEmpty()) {
            val actionsCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(8f)
                }
            }
            card.actions.forEach { act ->
                val isNav = act.actionType == "NAVIGATE"
                val canRetry = card.approvalStatus == GeminiHelpChatModels.ActionStatus.PURCHASE_FAILED ||
                    card.approvalStatus == GeminiHelpChatModels.ActionStatus.BACKEND_UNAVAILABLE ||
                    card.approvalStatus == GeminiHelpChatModels.ActionStatus.PENDING_SYNC
                if (isTerminal && !isNav && !canRetry) {
                    return@forEach
                }
                val isPrimary = act.style == "PRIMARY"
                val fg = if (isPrimary) p.onAccent else if (isNav) p.accentGold else p.textPrimary
                val bg = if (isPrimary) p.green else p.surfaceAlt
                val stroke = if (isPrimary) p.green else p.border
                actionsCol.addView(buildCardActionPill(
                    label = if (canRetry && !isNav && !act.label.startsWith("Retry", ignoreCase = true)) "Retry ${act.label}" else act.label,
                    tagName = "gemini_action_btn_${act.actionId}",
                    fgHex = fg,
                    bgHex = bg,
                    strokeHex = stroke,
                    weight = 0f
                ) { onActionButtonClick(msg, act) }.apply {
                    (layoutParams as LinearLayout.LayoutParams).bottomMargin = dp(6f)
                })
            }
            if (actionsCol.childCount > 0) container.addView(actionsCol)
        }

        if (card.technicalDetailsJson.isNotBlank() || card.requestId.isNotBlank()) {
            val detailsBox = TextView(context).apply {
                tag = "gemini_action_tech_body_${card.requestId}"
                textSize = 10.5f
                typeface = EverydayTropicalTheme.monoRegular(context)
                setTextColor(Color.parseColor(p.textSecondary))
                setPadding(dp(8f), dp(6f), dp(8f), dp(6f))
                background = GradientDrawable().apply {
                    cornerRadius = dpF(8f)
                    setColor(Color.parseColor(p.surfaceAlt))
                }
                visibility = GONE
                val formattedTech = buildString {
                    val parsed = runCatching { org.json.JSONObject(card.technicalDetailsJson) }.getOrNull()
                    if (parsed != null && parsed.length() > 0) {
                        val keys = parsed.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            append(k).append(": ").append(parsed.opt(k)).append('\n')
                        }
                    } else {
                        append("request_id: ").append(card.requestId).append('\n')
                        if (card.transactionId.isNotBlank()) append("transaction_id: ").append(card.transactionId).append('\n')
                        if (card.policyResult.isNotBlank()) append("policy_result: ").append(card.policyResult).append('\n')
                        if (card.backendStatus.isNotBlank()) append("backend_status: ").append(card.backendStatus)
                    }
                }.trim()
                text = formattedTech
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(4f)
                }
            }
            val toggleTv = TextView(context).apply {
                text = "Technical details ▼"
                tag = "gemini_action_tech_toggle_${card.requestId}"
                textSize = 11f
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(p.textDim))
                setPadding(0, dp(6f), dp(6f), dp(2f))
                setOnClickListener {
                    val show = detailsBox.visibility != VISIBLE
                    detailsBox.visibility = if (show) VISIBLE else GONE
                    text = if (show) "Technical details ▲" else "Technical details ▼"
                }
            }
            container.addView(toggleTv)
            container.addView(detailsBox)
        }

        return container
    }

    private fun buildCardActionPill(
        label: String,
        tagName: String,
        fgHex: String,
        bgHex: String,
        strokeHex: String,
        weight: Float,
        onClick: () -> Unit
    ): TextView = TextView(context).apply {
        text = label
        tag = tagName
        textSize = 12f
        typeface = EverydayTropicalTheme.sansBold(context)
        minHeight = dp(40f)
        gravity = Gravity.CENTER
        setTextColor(Color.parseColor(fgHex))
        background = GradientDrawable().apply {
            cornerRadius = dpF(10f)
            setColor(Color.parseColor(bgHex))
            setStroke(dp(1f), Color.parseColor(strokeHex))
        }
        setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
        layoutParams = if (weight > 0f) {
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight)
        } else {
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        setOnClickListener { onClick() }
    }

    private fun buildTypingIndicator(p: EverydayTropicalTheme.TropicalPalette): LinearLayout {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            tag = "gemini_chat_typing_indicator"
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8f)
            }
        }
        val avatarOrb = FrameLayout(context).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(
                    Color.parseColor(if (p.isLight) "#4964DC" else "#566FE0"),
                    Color.parseColor(if (p.isLight) "#6D54C9" else "#7B61D6")
                )
            ).apply {
                shape = GradientDrawable.OVAL
                setStroke(dp(1f), Color.parseColor(p.accentGold))
            }
            layoutParams = LayoutParams(dp(28f), dp(28f)).apply { rightMargin = dp(8f) }
            addView(GeminiFloatingHelpButton.GeminiSparkleGlyphView(context).apply {
                layoutParams = FrameLayout.LayoutParams(dp(16f), dp(16f), Gravity.CENTER)
            })
        }
        row.addView(avatarOrb)

        val pill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14f), dp(10f), dp(14f), dp(10f))
            background = GradientDrawable().apply {
                cornerRadius = dpF(16f)
                setColor(Color.parseColor(if (p.isLight) "#F9FBF7" else "#102B20"))
                setStroke(dp(1f), Color.parseColor(p.border))
            }
        }
        pill.addView(TextView(context).apply {
            text = "Gemma is reviewing your context & tools"
            textSize = 12.5f
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(p.textSecondary))
            setPadding(0, 0, dp(8f), 0)
        })
        val dotsTv = TextView(context).apply {
            text = "● ● ●"
            textSize = 10.5f
            setTextColor(Color.parseColor(if (p.isLight) "#4964DC" else "#8CA3FF"))
        }
        pill.addView(dotsTv)
        row.addView(pill)

        typingAnimator = ValueAnimator.ofFloat(0.3f, 1f).apply {
            duration = 620L
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener { anim -> dotsTv.alpha = anim.animatedValue as Float }
            start()
        }
        return row
    }

    /**
     * Converts lightweight markdown bullets (- / *), numbered steps, bold (**text**), and paragraph
     * spacing into clean readable Android CharSequence while preserving line breaks.
     */
    private fun formatStructuredReply(raw: String): CharSequence {
        val lines = raw.replace("\r\n", "\n").split('\n')
        val formattedLines = lines.map { line ->
            val trimmed = line.trimStart()
            when {
                trimmed.startsWith("- ") -> "• ${trimmed.removePrefix("- ")}"
                trimmed.startsWith("* ") -> "• ${trimmed.removePrefix("* ")}"
                trimmed.startsWith("### ") -> "**${trimmed.removePrefix("### ").trim()}**"
                trimmed.startsWith("## ") -> "**${trimmed.removePrefix("## ").trim()}**"
                else -> line
            }
        }.joinToString("\n")

        val out = SpannableStringBuilder()
        var idx = 0
        while (idx < formattedLines.length) {
            val startBold = formattedLines.indexOf("**", idx)
            if (startBold < 0) {
                out.append(formattedLines.substring(idx))
                break
            }
            val endBold = formattedLines.indexOf("**", startBold + 2)
            if (endBold < 0) {
                out.append(formattedLines.substring(idx))
                break
            }
            out.append(formattedLines.substring(idx, startBold))
            val spanStart = out.length
            out.append(formattedLines.substring(startBold + 2, endBold))
            out.setSpan(StyleSpan(Typeface.BOLD), spanStart, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            idx = endBold + 2
        }
        return out
    }

    private fun dpF(v: Float): Float = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics
    )

    private fun dp(v: Float): Int = dpF(v).toInt().coerceAtLeast(1)
}
