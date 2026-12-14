@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Compact, inset-aware floating Gemini AI Live Help button anchored to bottom-right.
 *
 * Visual design:
 * - Uses a Gemini-inspired blue-purple gradient orb framed with a refined botanical rim
 *   so it reads clearly in both Summer Day (Light) and Tropical Monsoon (Dark) themes.
 * - Optional dismissible "Gemini Help" tooltip pill beside the FAB.
 * - Entrance scale/alpha animation + tactile pressed feedback.
 * - Respects navigation bar / bottom bar height and obeys Strict Session & Exam Protection locks.
 */
class GeminiFloatingHelpButton(
    context: Context,
    private val onOpenChat: () -> Unit
) : FrameLayout(context) {

    private var currentScreen: GeminiHelpChatModels.ScreenContext = GeminiHelpChatModels.ScreenContext.HOME
    private var hostBlocking: Boolean = false
    private var currentBottomOffsetPx: Int = dp(76f)
    private var currentRightOffsetPx: Int = dp(16f)
    private var hasAnimatedEntrance = false

    private val rowLayout: LinearLayout
    private val tooltipPill: LinearLayout
    private val tooltipLabel: TextView
    private val tooltipDismissBtn: TextView
    private val fabContainer: FrameLayout
    private val sparkleView: GeminiSparkleGlyphView

    private val themeListener: (EverydayTropicalTheme.ThemeMode) -> Unit = {
        post { applyTheme() }
    }

    init {
        tag = "gemini_floating_help_container"
        clipChildren = false
        clipToPadding = false
        layoutParams = LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.END
        ).apply {
            bottomMargin = currentBottomOffsetPx
            rightMargin = currentRightOffsetPx
        }

        rowLayout = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
        }

        // Optional dismissible tooltip pill ("Gemini Help")
        tooltipPill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            tag = "gemini_help_tooltip"
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = dp(10f) }
            elevation = dpF(4f)
            setOnClickListener {
                GeminiHelpChatStore.getInstance(context).setTooltipDismissed(context, true)
                updateTooltipVisibility()
                handleOpenChatClick()
            }
        }

        tooltipLabel = TextView(context).apply {
            text = "Gemini Help"
            textSize = 12.5f
            typeface = EverydayTropicalTheme.sansBold(context)
            includeFontPadding = false
            setPadding(dp(12f), dp(8f), dp(4f), dp(8f))
        }
        tooltipPill.addView(tooltipLabel)

        tooltipDismissBtn = TextView(context).apply {
            text = "✕"
            textSize = 12f
            tag = "gemini_help_tooltip_dismiss"
            contentDescription = "Dismiss Gemini Help label"
            gravity = Gravity.CENTER
            minWidth = dp(34f)
            minHeight = dp(34f)
            setPadding(dp(4f), dp(6f), dp(10f), dp(6f))
            setOnClickListener {
                GeminiHelpChatStore.getInstance(context).setTooltipDismissed(context, true)
                animateTooltipDismiss()
            }
        }
        tooltipPill.addView(tooltipDismissBtn)
        rowLayout.addView(tooltipPill)

        // Compact circular Gemini FAB (>= 48dp touch target)
        val fabSizePx = dp(54f)
        fabContainer = FrameLayout(context).apply {
            tag = "gemini_floating_help_button"
            contentDescription = "Open Gemini AI Live Help"
            isClickable = true
            isFocusable = true
            minimumWidth = dp(48f)
            minimumHeight = dp(48f)
            elevation = dpF(7f)
            layoutParams = LinearLayout.LayoutParams(fabSizePx, fabSizePx)
        }

        sparkleView = GeminiSparkleGlyphView(context).apply {
            layoutParams = LayoutParams(dp(28f), dp(28f), Gravity.CENTER)
        }
        fabContainer.addView(sparkleView)

        fabContainer.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.animate().scaleX(0.91f).scaleY(0.91f).setDuration(90L).start()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.animate().scaleX(1f).scaleY(1f).setDuration(140L).start()
                }
            }
            false
        }
        fabContainer.setOnClickListener {
            handleOpenChatClick()
        }

        rowLayout.addView(fabContainer)
        addView(rowLayout)

        applyTheme()
        updateTooltipVisibility()
        refreshPolicyVisibility()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        EverydayTropicalTheme.addListener(themeListener)
        applyTheme()
        refreshPolicyVisibility()
        if (visibility == View.VISIBLE && !hasAnimatedEntrance) {
            hasAnimatedEntrance = true
            alpha = 0f
            scaleX = 0.84f
            scaleY = 0.84f
            animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(260L)
                .setInterpolator(DecelerateInterpolator())
                .start()
        }
    }

    override fun onDetachedFromWindow() {
        EverydayTropicalTheme.removeListener(themeListener)
        super.onDetachedFromWindow()
    }

    fun setScreenContext(screen: GeminiHelpChatModels.ScreenContext) {
        currentScreen = screen
    }

    fun setHostProtectedBlocking(blocking: Boolean) {
        if (hostBlocking != blocking) {
            hostBlocking = blocking
            refreshPolicyVisibility()
        }
    }

    fun updateBottomInsetOffset(bottomMarginPx: Int, rightMarginPx: Int = dp(16f)) {
        val safeBottom = bottomMarginPx.coerceAtLeast(dp(14f))
        val safeRight = rightMarginPx.coerceAtLeast(dp(12f))
        if (currentBottomOffsetPx != safeBottom || currentRightOffsetPx != safeRight) {
            currentBottomOffsetPx = safeBottom
            currentRightOffsetPx = safeRight
            val lp = (layoutParams as? LayoutParams) ?: LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.END
            )
            lp.bottomMargin = safeBottom
            lp.rightMargin = safeRight
            layoutParams = lp
        }
    }

    fun refreshPolicyVisibility(): Boolean {
        val policy = GeminiHelpContextBuilder.evaluateStrictSessionPolicy(context)
        val shouldShow = policy.allowed && !hostBlocking
        val targetVis = if (shouldShow) View.VISIBLE else View.GONE
        if (visibility != targetVis) {
            visibility = targetVis
        }
        fabContainer.isEnabled = shouldShow
        tooltipPill.isEnabled = shouldShow
        return shouldShow
    }

    fun applyTheme() {
        val p = EverydayTropicalTheme.palette(context)
        val isLight = p.isLight

        // StrictRecords botanical emerald-green palette with warm ivory/antique gold rim
        val startColor = Color.parseColor(if (isLight) "#1B5E3A" else "#236B43")
        val endColor = Color.parseColor(if (isLight) "#124228" else "#154D2F")
        val rimColor = Color.parseColor(if (isLight) "#FCF9F2" else p.accentGold)

        fabContainer.background = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(startColor, endColor)
        ).apply {
            shape = GradientDrawable.OVAL
            setStroke(dp(1.6f), rimColor)
        }
        sparkleView.setColors(
            primary = Color.parseColor("#FCF9F2"),
            accent = Color.parseColor(if (isLight) "#E8D5A3" else "#D4B56B")
        )

        val pillFill = Color.parseColor(if (isLight) "#FBF7EE" else "#122B20")
        val pillStroke = Color.parseColor(if (isLight) "#1B5E3A" else "#C5A153")
        tooltipPill.background = GradientDrawable().apply {
            cornerRadius = dpF(99f)
            setColor(pillFill)
            setStroke(dp(1.2f), pillStroke)
        }
        tooltipLabel.setTextColor(Color.parseColor(p.textPrimary))
        tooltipDismissBtn.setTextColor(Color.parseColor(p.textSecondary))
    }

    private fun updateTooltipVisibility() {
        val dismissed = GeminiHelpChatStore.getInstance(context).isTooltipDismissed(context)
        tooltipPill.visibility = if (dismissed) View.GONE else View.VISIBLE
    }

    private fun animateTooltipDismiss() {
        tooltipPill.animate()
            .alpha(0f)
            .translationX(dpF(12f))
            .setDuration(180L)
            .withEndAction {
                tooltipPill.visibility = View.GONE
                tooltipPill.alpha = 1f
                tooltipPill.translationX = 0f
            }
            .start()
    }

    private fun handleOpenChatClick() {
        if (!refreshPolicyVisibility()) return
        onOpenChat()
    }

    private fun dpF(value: Float): Float = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        value,
        resources.displayMetrics
    )

    private fun dp(value: Float): Int = dpF(value).toInt().coerceAtLeast(1)

    /**
     * Crisp Canvas vector drawing of the 4-point Gemini sparkle + micro accent star.
     */
    class GeminiSparkleGlyphView(context: Context) : View(context) {
        private var primaryColor: Int = Color.WHITE
        private var accentColor: Int = Color.parseColor("#EDE9FE")

        private val mainPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val smallPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val chatBubblePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val starPath = Path()
        private val subStarPath = Path()
        private val arcRect = RectF()

        fun setColors(primary: Int, accent: Int) {
            primaryColor = primary
            accentColor = accent
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            val cx = w * 0.46f
            val cy = h * 0.50f
            val r = minOf(w, h) * 0.34f

            mainPaint.shader = LinearGradient(
                cx - r, cy - r, cx + r, cy + r,
                primaryColor, accentColor, Shader.TileMode.CLAMP
            )
            smallPaint.color = accentColor
            chatBubblePaint.color = accentColor
            chatBubblePaint.strokeWidth = minOf(w, h) * 0.07f

            // Main 4-point Gemini sparkle
            buildFourPointStar(starPath, cx, cy, r, r * 0.28f)
            canvas.drawPath(starPath, mainPaint)

            // Secondary sparkle top-right
            val sx = w * 0.78f
            val sy = h * 0.25f
            val sr = minOf(w, h) * 0.14f
            buildFourPointStar(subStarPath, sx, sy, sr, sr * 0.30f)
            canvas.drawPath(subStarPath, smallPaint)

            // Subtle chat curve lower-right
            arcRect.set(w * 0.14f, h * 0.14f, w * 0.86f, h * 0.86f)
            canvas.drawArc(arcRect, 12f, 52f, false, chatBubblePaint)
        }

        private fun buildFourPointStar(path: Path, cx: Float, cy: Float, outerR: Float, innerR: Float) {
            path.reset()
            path.moveTo(cx, cy - outerR)
            path.quadTo(cx + innerR * 0.4f, cy - innerR * 0.4f, cx + outerR, cy)
            path.quadTo(cx + innerR * 0.4f, cy + innerR * 0.4f, cx, cy + outerR)
            path.quadTo(cx - innerR * 0.4f, cy + innerR * 0.4f, cx - outerR, cy)
            path.quadTo(cx - innerR * 0.4f, cy - innerR * 0.4f, cx, cy - outerR)
            path.close()
        }
    }
}
