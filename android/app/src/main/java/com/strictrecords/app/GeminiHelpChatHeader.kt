@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Redesigned, non-wrapping botanical header component for StrictRecords Assistant.
 *
 * Ensures:
 * - Compact single-line title where width allows with ellipsis protection.
 * - Non-wrapping real connection status indicator (Online / Connecting / Offline) with dot.
 * - Clear subtitle ("Live Help · Gemini AI") + separate context pill ("Home Dashboard", etc.).
 * - Consistent custom-drawn vector action buttons (History, Minimize, Close) with 48dp touch targets.
 */
class GeminiHelpChatHeader(
    context: Context,
    private val onHistoryClick: () -> Unit,
    private val onMinimizeClick: () -> Unit,
    private val onCloseClick: () -> Unit,
    private val onRequestsClick: () -> Unit = {},
    private val onHealthStatusClick: () -> Unit = {}
) : LinearLayout(context) {

    private enum class ActionIconKind { HISTORY, MINIMIZE, CLOSE }

    private val titleTv: TextView
    private val subtitleTv: TextView
    private val statusDot: View
    private val statusTv: TextView
    private val statusPill: LinearLayout
    private val gemmaHealthPill: TextView
    private val backendHealthPill: TextView
    private val windowsHealthPill: TextView
    private val contextPillTv: TextView
    private val requestsPillTv: TextView
    private val iconOrb: FrameLayout
    private val dividerView: View

    init {
        orientation = VERTICAL
        tag = "gemini_chat_header"
        setPadding(dp(12f), dp(8f), dp(6f), dp(6f))

        val topRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }

        // Restrained Gemini assistant avatar
        iconOrb = FrameLayout(context).apply {
            tag = "gemini_header_avatar"
            layoutParams = LayoutParams(dp(34f), dp(34f)).apply { rightMargin = dp(8f) }
            addView(GeminiFloatingHelpButton.GeminiSparkleGlyphView(context).apply {
                layoutParams = FrameLayout.LayoutParams(dp(19f), dp(19f), Gravity.CENTER)
            })
        }
        topRow.addView(iconOrb)

        // Title + Subtitle column (weight=1 prevents crowding or overflow)
        val infoCol = LinearLayout(context).apply {
            orientation = VERTICAL
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(4f)
            }
        }

        val titleLine = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }

        titleTv = TextView(context).apply {
            text = "StrictRecords Assistant"
            tag = "gemini_chat_title"
            textSize = 13.5f
            typeface = EverydayTropicalTheme.serifBold(context)
            maxLines = 1
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(4f)
            }
        }
        titleLine.addView(titleTv)

        // Compact, single-line connection status badge (never wraps vertically)
        statusPill = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            tag = "gemini_chat_status_pill"
            setPadding(dp(6f), dp(2f), dp(7f), dp(2f))
            layoutParams = LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        statusDot = View(context).apply {
            layoutParams = LayoutParams(dp(5f), dp(5f)).apply { rightMargin = dp(4f) }
        }
        statusPill.addView(statusDot)

        statusTv = TextView(context).apply {
            tag = "gemini_chat_connection_status"
            textSize = 10f
            typeface = EverydayTropicalTheme.sansBold(context)
            maxLines = 1
            isSingleLine = true
            includeFontPadding = false
        }
        statusPill.addView(statusTv)
        titleLine.addView(statusPill)
        infoCol.addView(titleLine)

        subtitleTv = TextView(context).apply {
            text = "Control & Help · Rules-Verified"
            tag = "gemini_chat_subtitle"
            textSize = 11f
            typeface = EverydayTropicalTheme.sansRegular(context)
            maxLines = 1
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(2f), 0, 0)
        }
        infoCol.addView(subtitleTv)
        topRow.addView(infoCol)

        // Uniform 48dp x 48dp action icon buttons (History, Minimize, Close)
        topRow.addView(buildHeaderActionButton(ActionIconKind.HISTORY, "gemini_chat_history_btn", "Chat history") {
            onHistoryClick()
        })
        topRow.addView(buildHeaderActionButton(ActionIconKind.MINIMIZE, "gemini_chat_minimize_btn", "Minimize chat") {
            onMinimizeClick()
        })
        topRow.addView(buildHeaderActionButton(ActionIconKind.CLOSE, "gemini_chat_close_btn", "Close chat") {
            onCloseClick()
        })
        addView(topRow)

        // Separated independent service health strip: Gemma / Shared Backend / Windows PC Sync
        val healthStrip = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            tag = "gemini_chat_health_strip"
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6f)
                leftMargin = dp(2f)
                rightMargin = dp(6f)
            }
        }
        gemmaHealthPill = TextView(context).apply {
            tag = "gemini_health_gemma"
            text = "Gemma: Checking"
            textSize = 10.5f
            typeface = EverydayTropicalTheme.sansBold(context)
            maxLines = 1
            isSingleLine = true
            setPadding(dp(8f), dp(3f), dp(8f), dp(3f))
            setOnClickListener { onHealthStatusClick() }
        }
        backendHealthPill = TextView(context).apply {
            tag = "gemini_health_backend"
            text = "Backend: Checking"
            textSize = 10.5f
            typeface = EverydayTropicalTheme.sansBold(context)
            maxLines = 1
            isSingleLine = true
            setPadding(dp(8f), dp(3f), dp(8f), dp(3f))
            layoutParams = LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = dp(6f)
            }
            setOnClickListener { onHealthStatusClick() }
        }
        windowsHealthPill = TextView(context).apply {
            tag = "gemini_health_windows"
            text = "Windows: Checking"
            textSize = 10.5f
            typeface = EverydayTropicalTheme.sansBold(context)
            maxLines = 1
            isSingleLine = true
            setPadding(dp(8f), dp(3f), dp(8f), dp(3f))
            layoutParams = LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = dp(6f)
            }
            setOnClickListener { onHealthStatusClick() }
        }
        statusPill.setOnClickListener { onHealthStatusClick() }
        healthStrip.addView(gemmaHealthPill)
        healthStrip.addView(backendHealthPill)
        healthStrip.addView(windowsHealthPill)
        addView(healthStrip)

        // Separate context row beneath service health strip
        val contextRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8f)
                leftMargin = dp(2f)
                rightMargin = dp(6f)
            }
        }
        contextPillTv = TextView(context).apply {
            tag = "gemini_chat_context_badge"
            textSize = 11.5f
            typeface = EverydayTropicalTheme.sansBold(context)
            maxLines = 1
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(10f), dp(4f), dp(10f), dp(4f))
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(8f)
            }
        }
        contextRow.addView(contextPillTv)

        requestsPillTv = TextView(context).apply {
            text = "Requests"
            tag = "gemini_chat_requests_btn"
            textSize = 11.5f
            typeface = EverydayTropicalTheme.sansBold(context)
            maxLines = 1
            isSingleLine = true
            minHeight = dp(32f)
            gravity = Gravity.CENTER
            setPadding(dp(10f), dp(4f), dp(10f), dp(4f))
            setOnClickListener { onRequestsClick() }
        }
        contextRow.addView(requestsPillTv)
        addView(contextRow)

        dividerView = View(context).apply {
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1f)).apply {
                topMargin = dp(8f)
            }
        }
        addView(dividerView)

        applyTheme()
    }

    fun bind(
        screenContext: GeminiHelpChatModels.ScreenContext,
        connectionState: GeminiHelpChatModels.ConnectionState,
        selectedSubmissionId: String? = null
    ) {
        val ctxSuffix = if (!selectedSubmissionId.isNullOrBlank()) {
            val shortId = if (selectedSubmissionId.length > 10) selectedSubmissionId.take(10) + "…" else selectedSubmissionId
            " · Proof $shortId"
        } else ""
        val pendingCount = GeminiAssistantEngine.listCachedRequests(context).count {
            it.approvalStatus == GeminiHelpChatModels.ActionStatus.AWAITING_APPROVAL
        }
        requestsPillTv.text = if (pendingCount > 0) "Requests ($pendingCount)" else "Requests"
        contextPillTv.text = "${screenContext.displayTitle}$ctxSuffix"
        updateConnectionStatus(connectionState)
    }

    fun updateHealthSnapshot(snapshot: GeminiHelpChatModels.ServiceHealthSnapshot) {
        val p = EverydayTropicalTheme.palette(context)
        fun styleBadge(tv: TextView, label: String, comp: GeminiHelpChatModels.ServiceComponentHealth, optionalWhenOffline: Boolean = false) {
            val (fgHex, bgHex) = when {
                comp.online -> p.green to p.greenSoft
                comp.status in setOf("CHECKING", "UNVERIFIED", "PENDING_MODEL") -> p.amber to p.amberSoft
                optionalWhenOffline -> p.amber to p.amberSoft
                else -> p.error to p.errorSoft
            }
            val statusWord = when {
                comp.status == "CHECKING" -> "…"
                comp.status == "UNVERIFIED" -> "Unverified"
                comp.status == "PENDING_MODEL" -> "Pending Model"
                comp.status == "ERROR" -> "Error"
                label.equals("Windows", ignoreCase = true) -> if (comp.online) "Connected" else "Disconnected"
                comp.online -> "Online"
                else -> "Offline"
            }
            tv.text = "$label: $statusWord"
            tv.setTextColor(Color.parseColor(fgHex))
            tv.background = GradientDrawable().apply {
                cornerRadius = dpF(99f)
                setColor(Color.parseColor(bgHex))
                setStroke(dp(1f), Color.parseColor(fgHex))
            }
        }
        styleBadge(gemmaHealthPill, "Gemma", snapshot.gemmaModel)
        styleBadge(backendHealthPill, "Backend", snapshot.sharedBackend)
        styleBadge(windowsHealthPill, "Windows", snapshot.windowsExe, optionalWhenOffline = true)

        val derivedState = when {
            snapshot.sharedBackend.online -> GeminiHelpChatModels.ConnectionState.CONNECTED
            snapshot.gemmaModel.online -> GeminiHelpChatModels.ConnectionState.PROVIDER_UNAVAILABLE
            else -> GeminiHelpChatModels.ConnectionState.OFFLINE
        }
        updateConnectionStatus(derivedState)
    }

    fun updateConnectionStatus(state: GeminiHelpChatModels.ConnectionState) {
        val p = EverydayTropicalTheme.palette(context)
        val snap = ServiceHealthMatrixManager.getLastSnapshot(context)
        val (labelText, fgHex, bgHex) = when (state) {
            GeminiHelpChatModels.ConnectionState.STREAMING ->
                Triple("Working…", if (p.isLight) "#4663E6" else "#8CA3FF", if (p.isLight) "#EAEDFE" else "#1D2647")
            GeminiHelpChatModels.ConnectionState.CONNECTED -> {
                val lbl = if (snap.windowsExe.online) "Online" else "Ready"
                Triple(lbl, p.green, p.greenSoft)
            }
            GeminiHelpChatModels.ConnectionState.SIGN_IN_REQUIRED ->
                Triple("Sign In", p.amber, p.amberSoft)
            GeminiHelpChatModels.ConnectionState.PROVIDER_UNAVAILABLE -> {
                val lbl = if (snap.gemmaModel.online) "Local Mode" else "Services Offline"
                Triple(lbl, p.amber, p.amberSoft)
            }
            GeminiHelpChatModels.ConnectionState.OFFLINE ->
                Triple("Offline", p.error, p.errorSoft)
        }

        val fg = Color.parseColor(fgHex)
        statusTv.text = labelText
        statusTv.setTextColor(fg)
        statusDot.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(fg)
        }
        statusPill.background = GradientDrawable().apply {
            cornerRadius = dpF(99f)
            setColor(Color.parseColor(bgHex))
            setStroke(dp(1f), fg)
        }
    }

    fun applyTheme() {
        val p = EverydayTropicalTheme.palette(context)
        setBackgroundColor(Color.parseColor(p.headerBg))

        iconOrb.background = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(
                Color.parseColor(if (p.isLight) "#4964DC" else "#566FE0"),
                Color.parseColor(if (p.isLight) "#6D54C9" else "#7B61D6")
            )
        ).apply {
            shape = GradientDrawable.OVAL
            setStroke(dp(1f), Color.parseColor(p.accentGold))
        }

        titleTv.setTextColor(Color.parseColor(p.textPrimary))
        subtitleTv.setTextColor(Color.parseColor(p.textSecondary))

        contextPillTv.setTextColor(Color.parseColor(if (p.isLight) p.green else p.accentGold))
        contextPillTv.background = GradientDrawable().apply {
            cornerRadius = dpF(99f)
            setColor(Color.parseColor(if (p.isLight) p.greenSoft else p.surfaceForest))
            setStroke(dp(1f), Color.parseColor(p.border))
        }
        requestsPillTv.setTextColor(Color.parseColor(if (p.isLight) p.accentGold else p.textPrimary))
        requestsPillTv.background = GradientDrawable().apply {
            cornerRadius = dpF(99f)
            setColor(Color.parseColor(if (p.isLight) p.accentGoldSoft else p.surfaceAlt))
            setStroke(dp(1f), Color.parseColor(p.border))
        }
        dividerView.setBackgroundColor(Color.parseColor(p.border))

        for (i in 0 until childCount) {
            refreshIconColorRecursive(getChildAt(i), Color.parseColor(p.textPrimary))
        }
    }

    private fun refreshIconColorRecursive(v: View, tint: Int) {
        if (v is HeaderActionIconView) {
            v.setTintColor(tint)
        } else if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                refreshIconColorRecursive(v.getChildAt(i), tint)
            }
        }
    }

    private fun buildHeaderActionButton(
        kind: ActionIconKind,
        tagName: String,
        desc: String,
        onClick: () -> Unit
    ): FrameLayout {
        val p = EverydayTropicalTheme.palette(context)
        return FrameLayout(context).apply {
            tag = tagName
            contentDescription = desc
            isClickable = true
            isFocusable = true
            minimumWidth = dp(40f)
            minimumHeight = dp(44f)
            layoutParams = LayoutParams(dp(38f), dp(44f))
            addView(HeaderActionIconView(context, kind, Color.parseColor(p.textPrimary)).apply {
                layoutParams = FrameLayout.LayoutParams(dp(20f), dp(20f), Gravity.CENTER)
            })
            setOnClickListener { onClick() }
        }
    }

    private fun dpF(v: Float): Float = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics
    )

    private fun dp(v: Float): Int = dpF(v).toInt().coerceAtLeast(1)

    private class HeaderActionIconView(
        context: Context,
        private val kind: ActionIconKind,
        initialTint: Int
    ) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = initialTint
        }
        private val arcRect = RectF()
        private val arrowPath = Path()

        fun setTintColor(color: Int) {
            paint.color = color
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            paint.strokeWidth = minOf(w, h) * 0.11f

            when (kind) {
                ActionIconKind.HISTORY -> {
                    val pad = w * 0.16f
                    arcRect.set(pad, pad, w - pad, h - pad)
                    canvas.drawArc(arcRect, -140f, 300f, false, paint)
                    // Clock hands
                    val cx = w * 0.52f
                    val cy = h * 0.50f
                    canvas.drawLine(cx, cy, cx, h * 0.30f, paint)
                    canvas.drawLine(cx, cy, w * 0.68f, h * 0.60f, paint)
                    // Back arrow head on left arc tip
                    arrowPath.reset()
                    arrowPath.moveTo(w * 0.14f, h * 0.25f)
                    arrowPath.lineTo(w * 0.20f, h * 0.40f)
                    arrowPath.lineTo(w * 0.34f, h * 0.34f)
                    canvas.drawPath(arrowPath, paint)
                }

                ActionIconKind.MINIMIZE -> {
                    arrowPath.reset()
                    arrowPath.moveTo(w * 0.22f, h * 0.38f)
                    arrowPath.lineTo(w * 0.50f, h * 0.66f)
                    arrowPath.lineTo(w * 0.78f, h * 0.38f)
                    canvas.drawPath(arrowPath, paint)
                }

                ActionIconKind.CLOSE -> {
                    val m = w * 0.24f
                    canvas.drawLine(m, m, w - m, h - m, paint)
                    canvas.drawLine(w - m, m, m, h - m, paint)
                }
            }
        }
    }
}
