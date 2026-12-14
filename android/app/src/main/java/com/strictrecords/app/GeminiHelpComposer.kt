@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import java.io.File

/**
 * Redesigned multiline composer bar with attachment picker + thumbnail preview,
 * live upload/analysis/action pipeline status strip, responsive tall text input,
 * disabled-when-empty send button, active sending progress indicator, and draft persistence.
 */
class GeminiHelpComposer(
    context: Context,
    private val suggestionStrip: GeminiHelpSuggestionStrip,
    private val onAttachClick: () -> Unit,
    private val onRemoveAttachmentClick: () -> Unit = {},
    private val onSendClick: (String) -> Unit,
    private val onDraftChanged: (String) -> Unit,
    private val onCancelClick: () -> Unit = {}
) : LinearLayout(context) {

    private val dividerView: View
    private val attachmentPreviewStrip: LinearLayout
    private val attachmentThumbIv: ImageView
    private val attachmentNameTv: TextView
    private val attachmentStageTv: TextView
    private val attachmentRemoveBtn: TextView
    private val errorStrip: LinearLayout
    private val errorTextTv: TextView
    private val errorRetryBtn: TextView
    private val attachBtn: FrameLayout
    private val attachIcon: AttachVectorIcon
    val inputEditText: EditText
    private val sendContainer: FrameLayout
    private val sendIcon: SendVectorIcon
    private val sendSpinner: ProgressBar

    private var isSendingState: Boolean = false
    private var isUpdatingProgrammatically: Boolean = false
    private var retryAction: (() -> Unit)? = null
    private var currentAttachment: GeminiHelpChatModels.EvidenceAttachmentConsent? = null

    init {
        orientation = VERTICAL
        tag = "gemini_chat_composer"
        setPadding(dp(12f), dp(6f), dp(12f), dp(14f))

        dividerView = View(context).apply {
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1f)).apply {
                bottomMargin = dp(6f)
            }
        }
        addView(dividerView)

        addView(suggestionStrip)

        // Compact composer-level error / retry strip when delivery fails
        errorStrip = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            tag = "gemini_composer_error_strip"
            visibility = GONE
            setPadding(dp(12f), dp(6f), dp(8f), dp(6f))
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8f)
            }
        }
        errorTextTv = TextView(context).apply {
            textSize = 12f
            typeface = EverydayTropicalTheme.sansRegular(context)
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(8f)
            }
        }
        errorStrip.addView(errorTextTv)

        errorRetryBtn = TextView(context).apply {
            text = "Retry"
            textSize = 12f
            typeface = EverydayTropicalTheme.sansBold(context)
            gravity = Gravity.CENTER
            minWidth = dp(52f)
            minHeight = dp(36f)
            setPadding(dp(12f), dp(4f), dp(12f), dp(4f))
            setOnClickListener { retryAction?.invoke() }
        }
        errorStrip.addView(errorRetryBtn)
        addView(errorStrip)

        // Attachment preview + upload/analysis pipeline indicator strip
        attachmentPreviewStrip = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            tag = "gemini_composer_attachment_strip"
            visibility = GONE
            setPadding(dp(10f), dp(6f), dp(8f), dp(6f))
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8f)
            }
        }
        attachmentThumbIv = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = LayoutParams(dp(40f), dp(40f)).apply { rightMargin = dp(8f) }
        }
        attachmentPreviewStrip.addView(attachmentThumbIv)
        val attInfoCol = LinearLayout(context).apply {
            orientation = VERTICAL
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(6f) }
        }
        attachmentNameTv = TextView(context).apply {
            tag = "gemini_attachment_name"
            textSize = 12f
            typeface = EverydayTropicalTheme.sansBold(context)
            maxLines = 1
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.MIDDLE
        }
        attachmentStageTv = TextView(context).apply {
            tag = "gemini_attachment_stage"
            textSize = 11f
            typeface = EverydayTropicalTheme.sansRegular(context)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        attInfoCol.addView(attachmentNameTv)
        attInfoCol.addView(attachmentStageTv)
        attachmentPreviewStrip.addView(attInfoCol)
        attachmentRemoveBtn = TextView(context).apply {
            text = "×"
            tag = "gemini_attachment_remove_btn"
            contentDescription = "Remove attachment"
            textSize = 17f
            gravity = Gravity.CENTER
            minWidth = dp(36f)
            minHeight = dp(36f)
            setOnClickListener {
                if (!isSendingState) onRemoveAttachmentClick()
            }
        }
        attachmentPreviewStrip.addView(attachmentRemoveBtn)
        addView(attachmentPreviewStrip)

        // Main input row: [Attach] [Multiline EditText] [Send/Progress]
        val inputRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.BOTTOM
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }

        attachBtn = FrameLayout(context).apply {
            tag = "gemini_chat_attach_btn"
            contentDescription = "Attach proof submission context"
            isClickable = true
            isFocusable = true
            minimumWidth = dp(48f)
            minimumHeight = dp(48f)
            layoutParams = LayoutParams(dp(48f), dp(48f)).apply {
                rightMargin = dp(6f)
                bottomMargin = dp(2f)
            }
            setOnClickListener {
                if (!isSendingState) onAttachClick()
            }
        }
        attachIcon = AttachVectorIcon(context).apply {
            layoutParams = FrameLayout.LayoutParams(dp(18f), dp(18f), Gravity.CENTER)
        }
        attachBtn.addView(attachIcon)
        inputRow.addView(attachBtn)

        inputEditText = EditText(context).apply {
            hint = "Ask Gemma to activate Gym Mode, check Coins, upload proof…"
            tag = "gemini_chat_input"
            textSize = 13.5f
            typeface = EverydayTropicalTheme.sansRegular(context)
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            maxLines = 5
            minHeight = dp(48f)
            minimumHeight = dp(48f)
            isVerticalScrollBarEnabled = true
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(6f)
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    updateSendButtonVisuals()
                    if (!isUpdatingProgrammatically) {
                        onDraftChanged(s?.toString().orEmpty())
                    }
                }
            })
        }
        inputRow.addView(inputEditText)

        sendContainer = FrameLayout(context).apply {
            tag = "gemini_chat_send_btn"
            contentDescription = "Send message to Gemma Assistant"
            isClickable = true
            isFocusable = true
            minimumWidth = dp(48f)
            minimumHeight = dp(48f)
            layoutParams = LayoutParams(dp(48f), dp(48f)).apply {
                bottomMargin = dp(2f)
            }
            setOnClickListener {
                if (isSendingState) {
                    onCancelClick()
                } else {
                    val txt = inputEditText.text?.toString()?.trim().orEmpty()
                    if (txt.isNotBlank() || currentAttachment != null) {
                        val outgoing = txt.ifBlank { "Analyze this attached proof photo and check my eligible action." }
                        onSendClick(outgoing)
                    }
                }
            }
        }
        sendIcon = SendVectorIcon(context).apply {
            layoutParams = FrameLayout.LayoutParams(dp(20f), dp(20f), Gravity.CENTER)
        }
        sendSpinner = ProgressBar(context, null, android.R.attr.progressBarStyleSmall).apply {
            visibility = GONE
            isIndeterminate = true
            indeterminateTintList = ColorStateList.valueOf(Color.WHITE)
            layoutParams = FrameLayout.LayoutParams(dp(20f), dp(20f), Gravity.CENTER)
        }
        sendContainer.addView(sendIcon)
        sendContainer.addView(sendSpinner)
        inputRow.addView(sendContainer)

        addView(inputRow)
        applyTheme()
        updateSendButtonVisuals()
    }

    fun setDraftText(text: String) {
        isUpdatingProgrammatically = true
        inputEditText.setText(text)
        inputEditText.setSelection(text.length)
        isUpdatingProgrammatically = false
        updateSendButtonVisuals()
    }

    fun clearDraftText() {
        setDraftText("")
    }

    fun currentText(): String = inputEditText.text?.toString().orEmpty()

    fun setSending(sending: Boolean) {
        isSendingState = sending
        attachBtn.isEnabled = !sending
        attachBtn.alpha = if (sending) 0.5f else 1f
        sendSpinner.visibility = if (sending) VISIBLE else GONE
        sendIcon.visibility = if (sending) GONE else VISIBLE
        updateSendButtonVisuals()
    }

    fun showError(message: String?, onRetry: (() -> Unit)? = null) {
        if (message.isNullOrBlank()) {
            errorStrip.visibility = GONE
            retryAction = null
        } else {
            errorTextTv.text = message
            retryAction = onRetry
            errorRetryBtn.visibility = if (onRetry != null) VISIBLE else GONE
            errorStrip.visibility = VISIBLE
        }
    }

    fun bindAttachment(attachment: GeminiHelpChatModels.EvidenceAttachmentConsent?) {
        currentAttachment = attachment
        if (attachment == null) {
            attachmentPreviewStrip.visibility = GONE
            attachmentThumbIv.setImageDrawable(null)
        } else {
            attachmentNameTv.text = attachment.fileName.ifBlank { "Attached image" }
            val detail = buildString {
                append(attachment.pipelineStage.displayLabel.ifBlank { "Attachment selected" })
                if (attachment.byteSize > 0L) append(" · ${(attachment.byteSize / 1024L).coerceAtLeast(1L)} KB")
                if (!attachment.consentGranted) append(" · Tap Allow Image or Send")
            }
            attachmentStageTv.text = detail
            val bmp = runCatching {
                val f = File(attachment.localFilePath)
                if (f.isFile) {
                    val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
                    BitmapFactory.decodeFile(f.absolutePath, opts)
                } else null
            }.getOrNull()
            if (bmp != null) {
                attachmentThumbIv.setImageBitmap(bmp)
                attachmentThumbIv.visibility = VISIBLE
            } else {
                attachmentThumbIv.visibility = GONE
            }
            attachmentPreviewStrip.visibility = VISIBLE
        }
        updateSendButtonVisuals()
    }

    fun updatePipelineStage(
        stage: GeminiHelpChatModels.ProofPipelineStage,
        detail: String = "",
        attachment: GeminiHelpChatModels.EvidenceAttachmentConsent? = null
    ) {
        if (attachment != null) {
            currentAttachment = attachment
        }
        val active = currentAttachment
        if (active == null && stage == GeminiHelpChatModels.ProofPipelineStage.NONE) {
            attachmentPreviewStrip.visibility = GONE
            return
        }
        attachmentNameTv.text = active?.fileName?.ifBlank { "Attached image" } ?: "Proof Attachment"
        attachmentStageTv.text = if (detail.isNotBlank()) "${stage.displayLabel} · $detail" else stage.displayLabel
        val p = EverydayTropicalTheme.palette(context)
        val stageColor = when (stage) {
            GeminiHelpChatModels.ProofPipelineStage.VALIDATION_APPROVED,
            GeminiHelpChatModels.ProofPipelineStage.ACTION_EXECUTED,
            GeminiHelpChatModels.ProofPipelineStage.UPLOADED -> p.green
            GeminiHelpChatModels.ProofPipelineStage.VALIDATION_REJECTED,
            GeminiHelpChatModels.ProofPipelineStage.ACTION_FAILED -> p.error
            else -> p.textSecondary
        }
        attachmentStageTv.setTextColor(Color.parseColor(stageColor))
        attachmentPreviewStrip.visibility = VISIBLE
    }

    fun updateBottomPadding(bottomInsetPx: Int) {
        setPadding(dp(12f), dp(6f), dp(12f), dp(12f) + bottomInsetPx)
    }

    fun applyTheme() {
        val p = EverydayTropicalTheme.palette(context)
        setBackgroundColor(Color.parseColor(p.surfaceSolid))
        dividerView.setBackgroundColor(Color.parseColor(p.border))

        attachmentPreviewStrip.background = GradientDrawable().apply {
            cornerRadius = dpF(12f)
            setColor(Color.parseColor(if (p.isLight) p.surfaceLow else p.surfaceForest))
            setStroke(dp(1f), Color.parseColor(p.border))
        }
        attachmentNameTv.setTextColor(Color.parseColor(p.textPrimary))
        attachmentStageTv.setTextColor(Color.parseColor(p.textSecondary))
        attachmentRemoveBtn.setTextColor(Color.parseColor(p.textSecondary))

        errorStrip.background = GradientDrawable().apply {
            cornerRadius = dpF(12f)
            setColor(Color.parseColor(p.errorSoft))
            setStroke(dp(1f), Color.parseColor(p.error))
        }
        errorTextTv.setTextColor(Color.parseColor(p.error))
        errorRetryBtn.setTextColor(Color.WHITE)
        errorRetryBtn.background = GradientDrawable().apply {
            cornerRadius = dpF(99f)
            setColor(Color.parseColor(p.error))
        }

        attachBtn.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor(if (p.isLight) p.surfaceAlt else p.surfaceForest))
            setStroke(dp(1f), Color.parseColor(p.border))
        }
        attachIcon.setTintColor(Color.parseColor(p.textPrimary))

        inputEditText.setTextColor(Color.parseColor(p.textPrimary))
        inputEditText.setHintTextColor(Color.parseColor(p.textDim))
        inputEditText.background = GradientDrawable().apply {
            cornerRadius = dpF(18f)
            setColor(Color.parseColor(p.bg))
            setStroke(dp(1f), Color.parseColor(p.border))
        }

        suggestionStrip.applyTheme()
        updateSendButtonVisuals()
    }

    private fun updateSendButtonVisuals() {
        val p = EverydayTropicalTheme.palette(context)
        val hasText = inputEditText.text?.toString()?.trim()?.isNotEmpty() == true
        val canSend = (hasText || currentAttachment != null) && !isSendingState
        sendContainer.isEnabled = canSend || isSendingState
        sendContainer.alpha = when {
            isSendingState -> 0.85f
            canSend -> 1f
            else -> 0.5f
        }

        sendContainer.contentDescription = if (isSendingState) "Stop active request" else "Send message to Gemma Assistant"
        if (isSendingState) {
            sendContainer.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor(p.error))
            }
        } else if (canSend) {
            sendContainer.background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(
                    Color.parseColor(if (p.isLight) "#4964DC" else "#566FE0"),
                    Color.parseColor(if (p.isLight) "#6D54C9" else "#7B61D6")
                )
            ).apply {
                shape = GradientDrawable.OVAL
            }
            sendIcon.setTintColor(Color.WHITE)
        } else {
            sendContainer.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor(if (p.isLight) p.surfaceLow else p.surfaceForest))
                setStroke(dp(1f), Color.parseColor(p.border))
            }
            sendIcon.setTintColor(Color.parseColor(p.textDim))
        }
    }

    private fun dpF(v: Float): Float = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics
    )

    private fun dp(v: Float): Int = dpF(v).toInt().coerceAtLeast(1)

    private class AttachVectorIcon(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            color = Color.WHITE
        }

        fun setTintColor(c: Int) {
            paint.color = c
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            paint.strokeWidth = minOf(w, h) * 0.12f
            val cx = w * 0.5f
            val cy = h * 0.5f
            val r = minOf(w, h) * 0.28f
            canvas.drawLine(cx - r, cy, cx + r, cy, paint)
            canvas.drawLine(cx, cy - r, cx, cy + r, paint)
        }
    }

    private class SendVectorIcon(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = Color.WHITE
        }
        private val path = Path()

        fun setTintColor(c: Int) {
            paint.color = c
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            paint.strokeWidth = minOf(w, h) * 0.12f
            // Crisp upward arrow icon
            canvas.drawLine(w * 0.50f, h * 0.78f, w * 0.50f, h * 0.24f, paint)
            path.reset()
            path.moveTo(w * 0.26f, h * 0.46f)
            path.lineTo(w * 0.50f, h * 0.22f)
            path.lineTo(w * 0.74f, h * 0.46f)
            canvas.drawPath(path, paint)
        }
    }
}
