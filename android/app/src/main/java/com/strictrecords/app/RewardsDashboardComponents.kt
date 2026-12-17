@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

/**
 * Shared typography scale, high-contrast card surfaces, custom Canvas emblems, and
 * theme-aware modal dialogs supporting the StrictRecords Rewards & Coins Marketplace screen.
 *
 * All visuals adapt dynamically to EverydayTropicalTheme (Light Summer Day & Dark Tropical Monsoon)
 * while maintaining high foreground legibility over botanical artwork at every font scale.
 */
object RewardsDashboardComponents {

    /**
     * Consistent Rewards screen typography scale in scalable SP units.
     * Minimum readable size across the entire screen is 13sp.
     */
    object Typography {
        const val PAGE_TITLE_SP = 25f
        const val SECTION_HEADING_SP = 20f
        const val CARD_TITLE_SP = 17.5f
        const val HERO_VALUE_SP = 32f
        const val PROMINENT_VALUE_SP = 26f
        const val BODY_SP = 15.5f
        const val SECONDARY_SP = 14.5f
        const val METADATA_SP = 13f
        const val BUTTON_SP = 15f
    }

    internal fun dp(context: Context, value: Float): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value,
            context.resources.displayMetrics
        ).toInt()

    internal fun dpF(context: Context, value: Float): Float =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value,
            context.resources.displayMetrics
        )

    internal fun shouldStackVertically(context: Context, compact: Boolean): Boolean =
        compact || context.resources.configuration.fontScale >= 1.15f

    internal fun withAlpha(hex: String, alpha: Int): Int {
        val base = Color.parseColor(hex)
        return Color.argb(alpha.coerceIn(0, 255), Color.red(base), Color.green(base), Color.blue(base))
    }

    /**
     * Near-opaque, high-contrast card surface so tropical artwork stays visible in margins
     * around cards without bright leaves, water reflections, or scenery interfering behind text.
     */
    internal fun readableCardSurfaceColor(pal: EverydayTropicalTheme.TropicalPalette, highlighted: Boolean = false): Int {
        return if (pal.isLight) {
            if (highlighted) Color.parseColor("#FAFCF8EF") else Color.parseColor("#F5FAF6EC")
        } else {
            if (highlighted) Color.parseColor("#F511231B") else Color.parseColor("#F00E1F18")
        }
    }

    /** Subtle inner container surface for grouped facts, offline callouts, or nested sub-blocks. */
    internal fun readableSubSurfaceColor(pal: EverydayTropicalTheme.TropicalPalette): Int {
        return if (pal.isLight) {
            Color.parseColor("#F2F1EADF")
        } else {
            Color.parseColor("#F0152B22")
        }
    }

    /** Uniform protective scrim color for compact header chips sitting directly over artwork. */
    internal fun readableHeaderBackdropColor(pal: EverydayTropicalTheme.TropicalPalette): Int {
        return if (pal.isLight) {
            Color.parseColor("#F2FAF6EC")
        } else {
            Color.parseColor("#EA0A1812")
        }
    }

    internal fun createReadableCardDrawable(
        context: Context,
        highlighted: Boolean = false,
        radiusDp: Float = 18f
    ): GradientDrawable {
        val pal = EverydayTropicalTheme.palette(context)
        val fill = readableCardSurfaceColor(pal, highlighted)
        val stroke = if (highlighted) {
            withAlpha(pal.accentGold, if (pal.isLight) 165 else 155)
        } else {
            if (pal.isLight) Color.parseColor("#D4C8B2") else Color.parseColor("#2E4D3E")
        }
        return GradientDrawable().apply {
            cornerRadius = dpF(context, radiusDp)
            setColor(fill)
            setStroke(dp(context, if (highlighted) 1.25f else 1f), stroke)
        }
    }

    internal fun createSubSurfaceDrawable(
        context: Context,
        accentBorderHex: String? = null,
        radiusDp: Float = 14f
    ): GradientDrawable {
        val pal = EverydayTropicalTheme.palette(context)
        val fill = readableSubSurfaceColor(pal)
        val stroke = if (accentBorderHex != null) {
            withAlpha(accentBorderHex, if (pal.isLight) 125 else 135)
        } else {
            if (pal.isLight) Color.parseColor("#DDD1BC") else Color.parseColor("#284638")
        }
        return GradientDrawable().apply {
            cornerRadius = dpF(context, radiusDp)
            setColor(fill)
            setStroke(dp(context, 1f), stroke)
        }
    }

    internal fun createText(
        context: Context,
        text: String,
        sizeSp: Float,
        colorHex: String,
        typeface: Typeface,
        preserveColor: Boolean = false,
        extraLineSpacingDp: Float = 2.5f
    ): TextView {
        return TextView(context).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
            this.typeface = typeface
            setTextColor(Color.parseColor(colorHex))
            if (preserveColor) tag = "tropical_preserve_color"
            if (extraLineSpacingDp > 0f) {
                setLineSpacing(dpF(context, extraLineSpacingDp), 1.06f)
            }
        }
    }

    internal fun toneColors(
        pal: EverydayTropicalTheme.TropicalPalette,
        tone: RewardsDashboardState.StatusTone
    ): Pair<String, String> = when (tone) {
        RewardsDashboardState.StatusTone.SUCCESS -> pal.green to pal.greenSoft
        RewardsDashboardState.StatusTone.GOLD -> pal.accentGoldText to pal.accentGoldSoft
        RewardsDashboardState.StatusTone.WARNING -> pal.amber to pal.amberSoft
        RewardsDashboardState.StatusTone.ERROR -> pal.error to pal.errorSoft
        RewardsDashboardState.StatusTone.NEUTRAL -> pal.textSecondary to pal.elevated
    }

    /** High-contrast status badge (minimum 13sp, wraps naturally if required). */
    internal fun createStatusPill(
        context: Context,
        label: String,
        tone: RewardsDashboardState.StatusTone
    ): TextView {
        val pal = EverydayTropicalTheme.palette(context)
        val (fg, bg) = toneColors(pal, tone)
        val pillBg = if (pal.isLight) withAlpha(bg, 245) else withAlpha(bg, 235)
        return TextView(context).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, Typography.METADATA_SP)
            typeface = EverydayTropicalTheme.sansBold(context)
            tag = "tropical_preserve_color"
            setTextColor(Color.parseColor(fg))
            gravity = Gravity.CENTER
            setPadding(dp(context, 12f), dp(context, 6f), dp(context, 12f), dp(context, 6f))
            background = GradientDrawable().apply {
                cornerRadius = dpF(context, 99f)
                setColor(pillBg)
                setStroke(dp(context, 1f), withAlpha(fg, if (pal.isLight) 95 else 125))
            }
        }
    }

    internal fun createHairlineDivider(context: Context, topDp: Float = 14f, bottomDp: Float = 14f): View {
        val pal = EverydayTropicalTheme.palette(context)
        return View(context).apply {
            setBackgroundColor(withAlpha(pal.border, if (pal.isLight) 175 else 155))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                maxOf(1, dp(context, 1f))
            ).apply {
                topMargin = dp(context, topDp)
                bottomMargin = dp(context, bottomDp)
            }
        }
    }

    /**
     * Accessible M3-compliant tonal button with >=48dp minimum touch target height,
     * 15sp bold text, and generous padding.
     */
    internal fun createTonalButton(
        context: Context,
        label: String,
        primary: Boolean,
        enabled: Boolean = true,
        accentHex: String? = null,
        fullWidth: Boolean = false,
        onClick: () -> Unit
    ): TextView {
        val pal = EverydayTropicalTheme.palette(context)
        val fillColor = when {
            !enabled -> withAlpha(pal.elevated, 225)
            primary -> Color.parseColor(accentHex ?: pal.accentGold)
            else -> if (pal.isLight) Color.parseColor("#F7F3EA") else Color.parseColor("#183228")
        }
        val outlineAccent = when {
            accentHex == pal.accentGold -> pal.accentGoldText
            accentHex != null -> accentHex
            else -> null
        }
        val textColor = when {
            !enabled -> Color.parseColor(pal.textSecondary)
            primary -> Color.parseColor(pal.onAccent)
            else -> Color.parseColor(outlineAccent ?: pal.textPrimary)
        }
        val strokeColor = when {
            !enabled -> withAlpha(pal.border, 160)
            primary -> Color.TRANSPARENT
            else -> withAlpha(outlineAccent ?: pal.borderInput, if (pal.isLight) 195 else 210)
        }
        return TextView(context).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, Typography.BUTTON_SP)
            typeface = EverydayTropicalTheme.sansBold(context)
            tag = "tropical_preserve_color"
            setTextColor(textColor)
            gravity = Gravity.CENTER
            isEnabled = enabled
            isClickable = true
            minHeight = dp(context, 48f)
            setPadding(dp(context, 16f), dp(context, 12f), dp(context, 16f), dp(context, 12f))
            background = GradientDrawable().apply {
                cornerRadius = dpF(context, 12f)
                setColor(fillColor)
                if (!primary) {
                    setStroke(dp(context, 1.2f), strokeColor)
                }
            }
            if (fullWidth) {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
            setOnClickListener { onClick() }
        }
    }

    /**
     * Clean vertical key-value detail block used across Eligibility, Gym Mode, and Reward Path
     * so labels and values never collide or truncate on narrow screens or large font scales.
     */
    internal fun createDetailFactRow(
        context: Context,
        label: String,
        value: String,
        valueColorHex: String? = null,
        monospaceValue: Boolean = false,
        bottomMarginDp: Float = 10f
    ): LinearLayout {
        val pal = EverydayTropicalTheme.palette(context)
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(context, bottomMarginDp)
            }
            addView(
                createText(
                    context = context,
                    text = label,
                    sizeSp = Typography.SECONDARY_SP,
                    colorHex = pal.textSecondary,
                    typeface = EverydayTropicalTheme.sansRegular(context),
                    extraLineSpacingDp = 1.5f
                )
            )
            addView(
                createText(
                    context = context,
                    text = value,
                    sizeSp = Typography.BODY_SP,
                    colorHex = valueColorHex ?: pal.textPrimary,
                    typeface = if (monospaceValue) EverydayTropicalTheme.monoBold(context) else EverydayTropicalTheme.sansBold(context),
                    preserveColor = valueColorHex != null,
                    extraLineSpacingDp = 2f
                ).apply {
                    setPadding(0, dp(context, 2f), 0, 0)
                }
            )
        }
    }

    /** Sub-section heading label (14sp uppercase tracking) inside multi-part cards like Gym Mode. */
    internal fun createSubSectionLabel(context: Context, title: String): TextView {
        val pal = EverydayTropicalTheme.palette(context)
        return TextView(context).apply {
            text = title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, Typography.SECONDARY_SP)
            typeface = EverydayTropicalTheme.sansBold(context)
            tag = "tropical_preserve_color"
            setTextColor(Color.parseColor(pal.accentGoldText))
            setPadding(0, 0, 0, dp(context, 8f))
        }
    }

    // ── Custom Canvas Views ──────────────────────────────────────────────

    /** Restrained antique-gold Coin medallion emblem. */
    class CoinEmblemView(context: Context) : View(context) {
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val innerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = EverydayTropicalTheme.serifBold(context)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val pal = EverydayTropicalTheme.palette(context)
            val cx = width / 2f
            val cy = height / 2f
            val r = minOf(width, height) / 2f - dpF(context, 2f)
            if (r <= 2f) return

            fillPaint.color = Color.parseColor(pal.accentGoldSoft)
            canvas.drawCircle(cx, cy, r, fillPaint)

            ringPaint.color = Color.parseColor(pal.accentGold)
            ringPaint.strokeWidth = dpF(context, 1.8f)
            canvas.drawCircle(cx, cy, r, ringPaint)

            innerPaint.color = withAlpha(pal.accentGold, 115)
            innerPaint.strokeWidth = dpF(context, 1f)
            canvas.drawCircle(cx, cy, r * 0.78f, innerPaint)

            glyphPaint.color = Color.parseColor(pal.accentGold)
            glyphPaint.textSize = r * 0.92f
            val fm = glyphPaint.fontMetrics
            val baseline = cy - (fm.ascent + fm.descent) / 2f
            canvas.drawText("C", cx, baseline, glyphPaint)
        }
    }

    /** Clean vector badge for Marketplace product cards (YouTube, Instagram, Social Combo). */
    class ProductBadgeView(
        context: Context,
        private val kind: RewardsDashboardState.ProductKind
    ) : View(context) {
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val iconFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val rect = RectF()
        private val path = Path()

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val pal = EverydayTropicalTheme.palette(context)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 4f || h <= 4f) return

            val accent = when (kind) {
                RewardsDashboardState.ProductKind.YOUTUBE -> pal.error
                RewardsDashboardState.ProductKind.INSTAGRAM -> pal.accentGold
                RewardsDashboardState.ProductKind.SOCIAL_COMBO -> pal.green
                RewardsDashboardState.ProductKind.GYM_HEART -> pal.green
                RewardsDashboardState.ProductKind.GENERIC -> pal.teal
            }
            val softBg = when (kind) {
                RewardsDashboardState.ProductKind.YOUTUBE -> pal.errorSoft
                RewardsDashboardState.ProductKind.INSTAGRAM -> pal.accentGoldSoft
                RewardsDashboardState.ProductKind.SOCIAL_COMBO -> pal.greenSoft
                RewardsDashboardState.ProductKind.GYM_HEART -> pal.greenSoft
                RewardsDashboardState.ProductKind.GENERIC -> pal.tealSoft
            }

            rect.set(dpF(context, 1f), dpF(context, 1f), w - dpF(context, 1f), h - dpF(context, 1f))
            bgPaint.color = Color.parseColor(softBg)
            canvas.drawRoundRect(rect, dpF(context, 11f), dpF(context, 11f), bgPaint)

            strokePaint.color = withAlpha(accent, 120)
            strokePaint.strokeWidth = dpF(context, 1.2f)
            canvas.drawRoundRect(rect, dpF(context, 11f), dpF(context, 11f), strokePaint)

            val cx = w / 2f
            val cy = h / 2f
            val u = minOf(w, h) * 0.24f

            strokePaint.color = Color.parseColor(accent)
            strokePaint.strokeWidth = dpF(context, 1.9f)
            iconFill.color = Color.parseColor(accent)

            when (kind) {
                RewardsDashboardState.ProductKind.YOUTUBE -> {
                    path.reset()
                    path.moveTo(cx - u * 0.65f, cy - u * 0.85f)
                    path.lineTo(cx + u * 0.95f, cy)
                    path.lineTo(cx - u * 0.65f, cy + u * 0.85f)
                    path.close()
                    canvas.drawPath(path, iconFill)
                }
                RewardsDashboardState.ProductKind.INSTAGRAM -> {
                    rect.set(cx - u, cy - u, cx + u, cy + u)
                    canvas.drawRoundRect(rect, u * 0.45f, u * 0.45f, strokePaint)
                    canvas.drawCircle(cx, cy, u * 0.44f, strokePaint)
                    canvas.drawCircle(cx + u * 0.56f, cy - u * 0.56f, u * 0.14f, iconFill)
                }
                RewardsDashboardState.ProductKind.SOCIAL_COMBO -> {
                    canvas.drawCircle(cx - u * 0.45f, cy, u * 0.58f, strokePaint)
                    canvas.drawCircle(cx + u * 0.45f, cy, u * 0.58f, strokePaint)
                }
                RewardsDashboardState.ProductKind.GYM_HEART -> {
                    path.reset()
                    path.moveTo(cx, cy + u * 0.85f)
                    path.cubicTo(cx - u * 0.95f, cy + u * 0.25f, cx - u * 1.0f, cy - u * 0.65f, cx - u * 0.45f, cy - u * 0.85f)
                    path.cubicTo(cx - u * 0.15f, cy - u * 0.95f, cx, cy - u * 0.55f, cx, cy - u * 0.45f)
                    path.cubicTo(cx, cy - u * 0.55f, cx + u * 0.15f, cy - u * 0.95f, cx + u * 0.45f, cy - u * 0.85f)
                    path.cubicTo(cx + u * 1.0f, cy - u * 0.65f, cx + u * 0.95f, cy + u * 0.25f, cx, cy + u * 0.85f)
                    path.close()
                    canvas.drawPath(path, iconFill)
                }
                RewardsDashboardState.ProductKind.GENERIC -> {
                    canvas.drawCircle(cx, cy, u * 0.72f, strokePaint)
                }
            }
        }
    }

    /** Crisp 3-heart accountability strip drawn without emojis or harsh neon fills. */
    class GymHeartsView(
        context: Context,
        private val remaining: Int,
        private val maxHearts: Int = 3
    ) : View(context) {
        private val filledPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val emptyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeJoin = Paint.Join.ROUND
        }
        private val heartPath = Path()

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val count = maxHearts.coerceAtLeast(1)
            val size = dp(context, 22f)
            val gap = dp(context, 8f)
            val desiredW = count * size + (count - 1) * gap
            val desiredH = size + dp(context, 2f)
            setMeasuredDimension(desiredW, desiredH)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val pal = EverydayTropicalTheme.palette(context)
            val count = maxHearts.coerceAtLeast(1)
            val size = dpF(context, 22f)
            val gap = dpF(context, 8f)
            val activeColor = when {
                remaining >= 3 -> Color.parseColor(pal.green)
                remaining == 2 -> Color.parseColor(pal.accentGold)
                remaining == 1 -> Color.parseColor(pal.amber)
                else -> Color.parseColor(pal.error)
            }
            filledPaint.color = activeColor
            emptyPaint.color = withAlpha(pal.textDim, 185)
            emptyPaint.strokeWidth = dpF(context, 1.8f)

            for (i in 0 until count) {
                val left = i * (size + gap)
                val top = dpF(context, 1f)
                buildHeartPath(heartPath, left, top, size)
                if (i < remaining) {
                    canvas.drawPath(heartPath, filledPaint)
                } else {
                    canvas.drawPath(heartPath, emptyPaint)
                }
            }
        }

        private fun buildHeartPath(path: Path, x: Float, y: Float, s: Float) {
            path.reset()
            path.moveTo(x + s * 0.5f, y + s * 0.86f)
            path.cubicTo(x + s * 0.08f, y + s * 0.58f, x + s * 0.04f, y + s * 0.24f, x + s * 0.28f, y + s * 0.14f)
            path.cubicTo(x + s * 0.42f, y + s * 0.08f, x + s * 0.5f, y + s * 0.22f, x + s * 0.5f, y + s * 0.28f)
            path.cubicTo(x + s * 0.5f, y + s * 0.22f, x + s * 0.58f, y + s * 0.08f, x + s * 0.72f, y + s * 0.14f)
            path.cubicTo(x + s * 0.96f, y + s * 0.24f, x + s * 0.92f, y + s * 0.58f, x + s * 0.5f, y + s * 0.86f)
            path.close()
        }
    }

    // ── Theme-Aware Modals ───────────────────────────────────────────────

    fun showCoinHistoryModal(
        context: Context,
        hero: RewardsDashboardState.CoinsHeroState,
        items: List<RewardsDashboardState.CoinTransactionItem>
    ) {
        val pal = EverydayTropicalTheme.palette(context)
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor(pal.modal))
            setPadding(dp(context, 20f), dp(context, 20f), dp(context, 20f), dp(context, 16f))
        }

        root.addView(TextView(context).apply {
            text = "Coin History"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, Typography.SECTION_HEADING_SP)
            typeface = EverydayTropicalTheme.serifBold(context)
            tag = "editorial_serif"
            setTextColor(Color.parseColor(pal.textPrimary))
        })
        root.addView(
            createText(
                context = context,
                text = "Available: ${RewardsDashboardState.formatWholeNumber(hero.availableCoins)}  ·  Lifetime spent: ${RewardsDashboardState.formatWholeNumber(hero.lifetimeCoinsSpent)}\n${hero.conversionRuleText}",
                sizeSp = Typography.SECONDARY_SP,
                colorHex = pal.textSecondary,
                typeface = EverydayTropicalTheme.sansRegular(context)
            ).apply {
                setPadding(0, dp(context, 6f), 0, dp(context, 14f))
            }
        )

        val scroll = ScrollView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        if (items.isEmpty()) {
            list.addView(
                createText(
                    context = context,
                    text = "No Coin transactions recorded yet. Earn ${hero.conversionThresholdPoints} eligible points to mint your first Coin.",
                    sizeSp = Typography.BODY_SP,
                    colorHex = pal.textSecondary,
                    typeface = EverydayTropicalTheme.sansRegular(context)
                ).apply {
                    setPadding(0, dp(context, 8f), 0, dp(context, 8f))
                }
            )
        } else {
            items.forEachIndexed { idx, item ->
                if (idx > 0) list.addView(createHairlineDivider(context, 10f, 10f))
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                }
                val topLine = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                topLine.addView(
                    createText(
                        context = context,
                        text = item.title,
                        sizeSp = Typography.BODY_SP,
                        colorHex = pal.textPrimary,
                        typeface = EverydayTropicalTheme.sansBold(context)
                    ).apply {
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    }
                )
                topLine.addView(
                    createText(
                        context = context,
                        text = item.amountLabel,
                        sizeSp = Typography.BODY_SP,
                        colorHex = if (item.isPositive) pal.green else pal.accentGold,
                        typeface = EverydayTropicalTheme.monoBold(context),
                        preserveColor = true
                    ).apply {
                        setPadding(dp(context, 10f), 0, 0, 0)
                    }
                )
                row.addView(topLine)
                if (item.detail.isNotBlank()) {
                    row.addView(
                        createText(
                            context = context,
                            text = item.detail,
                            sizeSp = Typography.SECONDARY_SP,
                            colorHex = pal.textSecondary,
                            typeface = EverydayTropicalTheme.sansRegular(context)
                        ).apply {
                            setPadding(0, dp(context, 4f), 0, 0)
                        }
                    )
                }
                if (item.timestampLabel.isNotBlank()) {
                    row.addView(
                        createText(
                            context = context,
                            text = item.timestampLabel,
                            sizeSp = Typography.METADATA_SP,
                            colorHex = pal.textSecondary,
                            typeface = EverydayTropicalTheme.sansRegular(context)
                        ).apply {
                            setPadding(0, dp(context, 3f), 0, 0)
                        }
                    )
                }
                list.addView(row)
            }
        }
        scroll.addView(list)
        root.addView(scroll)

        AlertDialog.Builder(context)
            .setView(root)
            .setPositiveButton("Close", null)
            .create()
            .also {
                it.show()
                EverydayTropicalTheme.styleThemeDialog(context, it)
            }
    }

    fun showFullMarketplaceModal(
        context: Context,
        hero: RewardsDashboardState.CoinsHeroState,
        products: List<RewardsDashboardState.MarketplaceProductItem>,
        purchases: List<RewardsDashboardState.PurchasedPackageItem>,
        onPurchase: (RewardsDashboardState.MarketplaceProductItem, () -> Unit) -> Unit,
        onRefund: (RewardsDashboardState.PurchasedPackageItem, () -> Unit) -> Unit
    ) {
        val pal = EverydayTropicalTheme.palette(context)
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor(pal.modal))
            setPadding(dp(context, 20f), dp(context, 20f), dp(context, 20f), dp(context, 16f))
        }

        root.addView(TextView(context).apply {
            text = "Coins Marketplace"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, Typography.SECTION_HEADING_SP)
            typeface = EverydayTropicalTheme.serifBold(context)
            tag = "editorial_serif"
            setTextColor(Color.parseColor(pal.textPrimary))
        })
        root.addView(
            createText(
                context = context,
                text = "${RewardsDashboardState.formatWholeNumber(hero.availableCoins)} Coins available  ·  ${RewardsDashboardState.formatWholeNumber(hero.eligiblePointsBalance)} eligible pts",
                sizeSp = Typography.SECONDARY_SP,
                colorHex = pal.textSecondary,
                typeface = EverydayTropicalTheme.sansRegular(context)
            ).apply {
                setPadding(0, dp(context, 5f), 0, dp(context, 14f))
            }
        )

        var dialogRef: AlertDialog? = null
        val scroll = ScrollView(context)
        val content = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

        content.addView(createSubSectionLabel(context, "Packages"))

        if (products.isEmpty()) {
            content.addView(
                createText(
                    context = context,
                    text = if (hero.syncState == RewardsDashboardState.MarketplaceSyncState.OFFLINE) {
                        "Marketplace is currently offline. Connect to the internet and refresh to browse or purchase packages."
                    } else {
                        "No marketplace packages loaded right now (${hero.syncState.label}). Refresh when connected."
                    },
                    sizeSp = Typography.BODY_SP,
                    colorHex = pal.textSecondary,
                    typeface = EverydayTropicalTheme.sansRegular(context)
                ).apply {
                    setPadding(0, dp(context, 4f), 0, dp(context, 10f))
                }
            )
        } else {
            products.forEachIndexed { idx, prod ->
                if (idx > 0) content.addView(createHairlineDivider(context, 12f, 12f))
                val itemBlock = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                }
                val topRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                topRow.addView(ProductBadgeView(context, prod.kind).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(context, 42f), dp(context, 42f)).apply {
                        rightMargin = dp(context, 12f)
                    }
                })
                val col = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                col.addView(
                    createText(
                        context = context,
                        text = prod.name,
                        sizeSp = Typography.CARD_TITLE_SP,
                        colorHex = pal.textPrimary,
                        typeface = EverydayTropicalTheme.sansBold(context)
                    )
                )
                col.addView(
                    createText(
                        context = context,
                        text = "${prod.durationLabel}  ·  ${prod.priceCoins} ${if (prod.priceCoins == 1) "Coin" else "Coins"}",
                        sizeSp = Typography.SECONDARY_SP,
                        colorHex = pal.textSecondary,
                        typeface = EverydayTropicalTheme.sansRegular(context)
                    ).apply {
                        setPadding(0, dp(context, 2f), 0, 0)
                    }
                )
                topRow.addView(col)
                itemBlock.addView(topRow)

                if (!prod.unavailableReason.isNullOrBlank()) {
                    itemBlock.addView(
                        createText(
                            context = context,
                            text = prod.unavailableReason,
                            sizeSp = Typography.SECONDARY_SP,
                            colorHex = pal.amber,
                            typeface = EverydayTropicalTheme.sansRegular(context),
                            preserveColor = true
                        ).apply {
                            setPadding(0, dp(context, 6f), 0, 0)
                        }
                    )
                }

                itemBlock.addView(
                    createTonalButton(
                        context = context,
                        label = if (prod.canPurchase) "Purchase for ${prod.priceCoins} ${if (prod.priceCoins == 1) "Coin" else "Coins"}" else "Unavailable",
                        primary = prod.canPurchase,
                        enabled = prod.canPurchase,
                        fullWidth = true
                    ) {
                        if (!prod.canPurchase) {
                            Toast.makeText(context, prod.unavailableReason ?: "Cannot purchase right now", Toast.LENGTH_SHORT).show()
                        } else {
                            onPurchase(prod) { dialogRef?.dismiss() }
                        }
                    }.apply {
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { topMargin = dp(context, 10f) }
                    }
                )
                content.addView(itemBlock)
            }
        }

        content.addView(createHairlineDivider(context, 16f, 12f))
        content.addView(createSubSectionLabel(context, "Active & Purchased Packages"))

        if (purchases.isEmpty()) {
            content.addView(
                createText(
                    context = context,
                    text = "No active or unused packages.",
                    sizeSp = Typography.BODY_SP,
                    colorHex = pal.textSecondary,
                    typeface = EverydayTropicalTheme.sansRegular(context)
                )
            )
        } else {
            purchases.forEachIndexed { idx, pkg ->
                if (idx > 0) content.addView(createHairlineDivider(context, 10f, 10f))
                val pkgBlock = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                pkgBlock.addView(
                    createText(
                        context = context,
                        text = pkg.productName,
                        sizeSp = Typography.CARD_TITLE_SP,
                        colorHex = pal.textPrimary,
                        typeface = EverydayTropicalTheme.sansBold(context)
                    )
                )
                val statusSummary = buildString {
                    append(pkg.status.replace("_", " ").lowercase(Locale.US).replaceFirstChar { it.uppercase(Locale.US) })
                    if (pkg.remainingSeconds > 0) {
                        append("  ·  ${RewardsDashboardState.formatMinutesSeconds(pkg.remainingSeconds)} left")
                    }
                    if (pkg.activationDeadline.isNotBlank()) {
                        append("\nValid until ${pkg.activationDeadline.take(16)}")
                    }
                }
                pkgBlock.addView(
                    createText(
                        context = context,
                        text = statusSummary,
                        sizeSp = Typography.SECONDARY_SP,
                        colorHex = pal.textSecondary,
                        typeface = EverydayTropicalTheme.sansRegular(context)
                    ).apply {
                        setPadding(0, dp(context, 4f), 0, 0)
                    }
                )
                if (pkg.canRefund) {
                    pkgBlock.addView(
                        createTonalButton(
                            context = context,
                            label = "Refund Unused Package",
                            primary = false,
                            accentHex = pal.amber,
                            fullWidth = true
                        ) {
                            onRefund(pkg) { dialogRef?.dismiss() }
                        }.apply {
                            layoutParams = LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT
                            ).apply { topMargin = dp(context, 10f) }
                        }
                    )
                }
                content.addView(pkgBlock)
            }
        }

        scroll.addView(content)
        root.addView(scroll)

        dialogRef = AlertDialog.Builder(context)
            .setView(root)
            .setPositiveButton("Done", null)
            .create()
            .also {
                it.show()
                EverydayTropicalTheme.styleThemeDialog(context, it)
            }
    }

    fun showRewardPathDetailsModal(
        context: Context,
        pathState: RewardsDashboardState.RewardPathState,
        verifiedScore: Int,
        onTestAppAccess: (String, Boolean) -> Unit
    ) {
        val pal = EverydayTropicalTheme.palette(context)
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor(pal.modal))
            setPadding(dp(context, 20f), dp(context, 20f), dp(context, 20f), dp(context, 16f))
        }

        root.addView(TextView(context).apply {
            text = "Reward Path & Privileges"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, Typography.SECTION_HEADING_SP)
            typeface = EverydayTropicalTheme.serifBold(context)
            tag = "editorial_serif"
            setTextColor(Color.parseColor(pal.textPrimary))
        })
        root.addView(
            createText(
                context = context,
                text = "Verified discipline score: $verifiedScore / 100 pts",
                sizeSp = Typography.SECONDARY_SP,
                colorHex = pal.textSecondary,
                typeface = EverydayTropicalTheme.sansRegular(context)
            ).apply {
                setPadding(0, dp(context, 5f), 0, dp(context, 14f))
            }
        )

        var dlg: AlertDialog? = null
        val scroll = ScrollView(context)
        val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

        pathState.privileges.forEachIndexed { idx, priv ->
            if (idx > 0) list.addView(createHairlineDivider(context, 10f, 10f))
            val privBlock = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            privBlock.addView(
                createText(
                    context = context,
                    text = priv.appName,
                    sizeSp = Typography.CARD_TITLE_SP,
                    colorHex = pal.textPrimary,
                    typeface = EverydayTropicalTheme.sansBold(context)
                )
            )
            privBlock.addView(
                createText(
                    context = context,
                    text = "Threshold: ${priv.requiredScore} pts  ·  ${if (priv.unlocked) "Unlocked" else priv.reason.ifBlank { "Locked" }}",
                    sizeSp = Typography.SECONDARY_SP,
                    colorHex = pal.textSecondary,
                    typeface = EverydayTropicalTheme.sansRegular(context)
                ).apply {
                    setPadding(0, dp(context, 3f), 0, dp(context, 8f))
                }
            )
            privBlock.addView(
                createTonalButton(
                    context = context,
                    label = if (priv.unlocked) "Access Allowed · Inspect" else "Inspect Unlock Rules",
                    primary = false,
                    accentHex = if (priv.unlocked) pal.green else pal.textPrimary,
                    fullWidth = true
                ) {
                    dlg?.dismiss()
                    onTestAppAccess(priv.appName, priv.unlocked)
                }
            )
            list.addView(privBlock)
        }
        scroll.addView(list)
        root.addView(scroll)

        dlg = AlertDialog.Builder(context)
            .setView(root)
            .setPositiveButton("Close", null)
            .create()
            .also {
                it.show()
                EverydayTropicalTheme.styleThemeDialog(context, it)
            }
    }

    fun showGymHeartReceiptModal(
        context: Context,
        receipt: RewardsDashboardState.GymHeartReceiptItem
    ) {
        val pal = EverydayTropicalTheme.palette(context)
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor(pal.modal))
            setPadding(dp(context, 20f), dp(context, 20f), dp(context, 20f), dp(context, 16f))
        }
        root.addView(TextView(context).apply {
            text = "Marketplace Receipt"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, Typography.SECTION_HEADING_SP)
            typeface = EverydayTropicalTheme.serifBold(context)
            tag = "editorial_serif"
            setTextColor(Color.parseColor(pal.textPrimary))
        })
        root.addView(
            createText(
                context = context,
                text = receipt.productName,
                sizeSp = Typography.CARD_TITLE_SP,
                colorHex = pal.accentGoldText,
                typeface = EverydayTropicalTheme.sansBold(context),
                preserveColor = true
            ).apply {
                setPadding(0, dp(context, 4f), 0, dp(context, 12f))
            }
        )

        val detailsBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(context, 14f)
            setPadding(pad, pad, pad, dp(context, 6f))
            background = createSubSurfaceDrawable(context, accentBorderHex = pal.green)
        }
        detailsBox.addView(createDetailFactRow(context, "Status", receipt.status.ifBlank { "PURCHASED" }, pal.green))
        detailsBox.addView(createDetailFactRow(context, "Coins spent", "-${receipt.coinsSpent} Coins", pal.accentGoldText, monospaceValue = true))
        detailsBox.addView(createDetailFactRow(context, "Hearts received", "+${receipt.heartsReceived} Purchased Heart", pal.green, monospaceValue = true))
        detailsBox.addView(createDetailFactRow(context, "Purchased at", receipt.purchasedAtLabel.ifBlank { "Confirmed" }))
        detailsBox.addView(createDetailFactRow(context, "Purchase ID", receipt.purchaseId.ifBlank { "—" }, monospaceValue = true))
        detailsBox.addView(createDetailFactRow(context, "Transaction ID", receipt.txId.ifBlank { "—" }, monospaceValue = true))
        detailsBox.addView(createDetailFactRow(context, "Idempotency Key", receipt.idempotencyKey.ifBlank { "—" }, monospaceValue = true))
        receipt.balanceAfter?.let { bal ->
            detailsBox.addView(
                createDetailFactRow(
                    context = context,
                    label = "Inventory after purchase",
                    value = "Weekly Free: ${bal.remainingWeeklyHearts}/${bal.weeklyIncludedHearts} · Purchased: ${bal.availablePurchasedHearts} · Total: ${bal.totalAvailableHearts}",
                    bottomMarginDp = 6f
                )
            )
        }
        root.addView(detailsBox)

        AlertDialog.Builder(context)
            .setView(root)
            .setPositiveButton("Close", null)
            .create()
            .also {
                it.show()
                EverydayTropicalTheme.styleThemeDialog(context, it)
            }
    }
}
