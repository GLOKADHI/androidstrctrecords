@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Custom lightweight vector icons, status pills, dividers, and detail modals
 * for the redesigned StrictRecords Schedule & Tasks daily planner.
 *
 * Strictly follows [EverydayTropicalTheme] across Dark (Tropical Monsoon) and
 * Light (Summer Day) palettes without neon glows or nested card clutter.
 */
object ScheduleTasksComponents {

    enum class PlannerIcon {
        CLOCK,
        SUNRISE,
        GRADUATION,
        FILM,
        COMPASS,
        ALERT_ROUTE,
        HISTORY,
        SHIELD,
        LAPTOP,
        EYE,
        EARBUDS,
        AUDIO
    }

    fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()

    fun toneColor(palette: EverydayTropicalTheme.TropicalPalette, tone: ScheduleTasksState.StatusTone): Int {
        val hex = when (tone) {
            ScheduleTasksState.StatusTone.SUCCESS -> palette.green
            ScheduleTasksState.StatusTone.GOLD -> palette.accentGoldText
            ScheduleTasksState.StatusTone.WARNING -> palette.amber
            ScheduleTasksState.StatusTone.ERROR -> palette.error
            ScheduleTasksState.StatusTone.INFO -> palette.teal
            ScheduleTasksState.StatusTone.NEUTRAL -> palette.textSecondary
        }
        return Color.parseColor(hex)
    }

    fun toneSoftBg(palette: EverydayTropicalTheme.TropicalPalette, tone: ScheduleTasksState.StatusTone): Int {
        val hex = when (tone) {
            ScheduleTasksState.StatusTone.SUCCESS -> palette.greenSoft
            ScheduleTasksState.StatusTone.GOLD -> palette.accentGoldSoft
            ScheduleTasksState.StatusTone.WARNING -> palette.amberSoft
            ScheduleTasksState.StatusTone.ERROR -> palette.errorSoft
            ScheduleTasksState.StatusTone.INFO -> palette.tealSoft
            ScheduleTasksState.StatusTone.NEUTRAL -> palette.surfaceAlt
        }
        return Color.parseColor(hex)
    }

    fun roundedBg(
        context: Context,
        fillColor: Int,
        radiusDp: Int,
        strokeColor: Int? = null,
        strokeWidthDp: Int = 1
    ): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(context, radiusDp).toFloat()
        setColor(fillColor)
        if (strokeColor != null && strokeWidthDp > 0) {
            setStroke(dp(context, strokeWidthDp).coerceAtLeast(1), strokeColor)
        }
    }

    fun withAlpha(color: Int, alphaFraction: Float): Int {
        val a = (alphaFraction.coerceIn(0f, 1f) * 255f).toInt()
        return Color.argb(a, Color.red(color), Color.green(color), Color.blue(color))
    }

    fun createPlannerSurface(
        context: Context,
        palette: EverydayTropicalTheme.TropicalPalette,
        radiusDp: Int = 18,
        accentBorderColor: Int? = null
    ): GradientDrawable {
        val fill = Color.parseColor(palette.surface)
        val border = accentBorderColor ?: withAlpha(Color.parseColor(palette.border), if (palette.isLight) 0.72f else 0.62f)
        return roundedBg(context, fill, radiusDp, border, 1)
    }

    fun createHairlineDivider(
        context: Context,
        palette: EverydayTropicalTheme.TropicalPalette,
        verticalMarginDp: Int = 10
    ): View = View(context).apply {
        setBackgroundColor(withAlpha(Color.parseColor(palette.border), if (palette.isLight) 0.55f else 0.45f))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(context, 1).coerceAtLeast(1)
        ).apply {
            topMargin = dp(context, verticalMarginDp)
            bottomMargin = dp(context, verticalMarginDp)
        }
    }

    fun createSectionHeading(
        context: Context,
        palette: EverydayTropicalTheme.TropicalPalette,
        eyebrow: String,
        title: String,
        trailingText: String? = null
    ): LinearLayout {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(context, 18)
                bottomMargin = dp(context, 8)
            }
        }
        val left = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        if (eyebrow.isNotBlank()) {
            left.addView(TextView(context).apply {
                text = eyebrow.uppercase()
                textSize = 11f
                letterSpacing = 0.08f
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(palette.accentGoldText))
                includeFontPadding = false
            })
        }
        left.addView(TextView(context).apply {
            text = title
            tag = "editorial_serif"
            textSize = 18f
            typeface = EverydayTropicalTheme.serifBold(context)
            setTextColor(Color.parseColor(palette.textPrimary))
            includeFontPadding = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(context, 2) }
        })
        row.addView(left)

        if (!trailingText.isNullOrBlank()) {
            row.addView(TextView(context).apply {
                text = trailingText
                textSize = 11.5f
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(palette.textSecondary))
                includeFontPadding = false
                setPadding(dp(context, 8), 0, 0, dp(context, 2))
            })
        }
        return row
    }

    fun createStatusPill(
        context: Context,
        palette: EverydayTropicalTheme.TropicalPalette,
        label: String,
        tone: ScheduleTasksState.StatusTone
    ): TextView {
        val fg = toneColor(palette, tone)
        val bg = withAlpha(toneSoftBg(palette, tone), if (palette.isLight) 0.92f else 0.85f)
        val border = withAlpha(fg, 0.38f)
        return TextView(context).apply {
            text = label
            tag = "tropical_preserve_color"
            textSize = 10.5f
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(fg)
            includeFontPadding = false
            setPadding(dp(context, 9), dp(context, 4), dp(context, 9), dp(context, 4))
            background = roundedBg(context, bg, 99, border, 1)
        }
    }

    fun createPrimaryActionButton(
        context: Context,
        palette: EverydayTropicalTheme.TropicalPalette,
        label: String,
        urgent: Boolean = false,
        onClick: () -> Unit
    ): TextView {
        val fillHex = when {
            urgent -> palette.amber
            palette.isLight -> palette.surfaceForest
            else -> palette.accentGold
        }
        val textHex = when {
            urgent -> palette.onAccent
            palette.isLight -> palette.onForest
            else -> palette.onAccent
        }
        return TextView(context).apply {
            text = label
            tag = "tropical_preserve_color"
            textSize = 13f
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(textHex))
            gravity = Gravity.CENTER
            includeFontPadding = false
            minHeight = dp(context, 48)
            setPadding(dp(context, 16), dp(context, 12), dp(context, 16), dp(context, 12))
            background = roundedBg(context, Color.parseColor(fillHex), 14)
            isClickable = true
            isFocusable = true
            contentDescription = label
            setOnClickListener { onClick() }
        }
    }

    fun createSecondaryActionButton(
        context: Context,
        palette: EverydayTropicalTheme.TropicalPalette,
        label: String,
        tone: ScheduleTasksState.StatusTone = ScheduleTasksState.StatusTone.NEUTRAL,
        onClick: () -> Unit
    ): TextView {
        val fg = if (tone == ScheduleTasksState.StatusTone.NEUTRAL) {
            Color.parseColor(palette.textPrimary)
        } else {
            toneColor(palette, tone)
        }
        val border = if (tone == ScheduleTasksState.StatusTone.NEUTRAL) {
            Color.parseColor(palette.borderInput)
        } else {
            withAlpha(fg, 0.42f)
        }
        val bg = withAlpha(Color.parseColor(palette.surfaceAlt), 0.78f)
        return TextView(context).apply {
            text = label
            tag = "tropical_preserve_color"
            textSize = 12f
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(fg)
            gravity = Gravity.CENTER
            includeFontPadding = false
            minHeight = dp(context, 44)
            setPadding(dp(context, 14), dp(context, 10), dp(context, 14), dp(context, 10))
            background = roundedBg(context, bg, 12, border, 1)
            isClickable = true
            isFocusable = true
            contentDescription = label
            setOnClickListener { onClick() }
        }
    }

    class PlannerIconView(
        context: Context,
        private val icon: PlannerIcon,
        private val colorInt: Int
    ) : View(context) {

        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = colorInt
        }

        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = colorInt
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            val s = minOf(w, h)
            if (s <= 0f) return
            strokePaint.strokeWidth = (s * 0.085f).coerceAtLeast(1.8f)
            val cx = w / 2f
            val cy = h / 2f
            val r = s * 0.36f

            when (icon) {
                PlannerIcon.CLOCK -> {
                    canvas.drawCircle(cx, cy, r, strokePaint)
                    canvas.drawLine(cx, cy, cx, cy - r * 0.55f, strokePaint)
                    canvas.drawLine(cx, cy, cx + r * 0.42f, cy + r * 0.18f, strokePaint)
                }
                PlannerIcon.SUNRISE -> {
                    val horizonY = cy + r * 0.42f
                    canvas.drawLine(cx - r * 1.05f, horizonY, cx + r * 1.05f, horizonY, strokePaint)
                    val arc = RectF(cx - r * 0.58f, horizonY - r * 0.58f, cx + r * 0.58f, horizonY + r * 0.58f)
                    canvas.drawArc(arc, 180f, 180f, false, strokePaint)
                    canvas.drawLine(cx, horizonY - r * 0.92f, cx, horizonY - r * 1.18f, strokePaint)
                    canvas.drawLine(cx - r * 0.72f, horizonY - r * 0.62f, cx - r * 0.92f, horizonY - r * 0.82f, strokePaint)
                    canvas.drawLine(cx + r * 0.72f, horizonY - r * 0.62f, cx + r * 0.92f, horizonY - r * 0.82f, strokePaint)
                }
                PlannerIcon.GRADUATION -> {
                    val path = Path().apply {
                        moveTo(cx, cy - r * 0.65f)
                        lineTo(cx + r * 1.05f, cy - r * 0.12f)
                        lineTo(cx, cy + r * 0.35f)
                        lineTo(cx - r * 1.05f, cy - r * 0.12f)
                        close()
                    }
                    canvas.drawPath(path, strokePaint)
                    canvas.drawLine(cx - r * 0.58f, cy + r * 0.12f, cx - r * 0.58f, cy + r * 0.68f, strokePaint)
                    canvas.drawLine(cx + r * 0.58f, cy + r * 0.12f, cx + r * 0.58f, cy + r * 0.68f, strokePaint)
                    canvas.drawArc(
                        RectF(cx - r * 0.58f, cy + r * 0.42f, cx + r * 0.58f, cy + r * 0.92f),
                        0f, 180f, false, strokePaint
                    )
                }
                PlannerIcon.FILM -> {
                    val rect = RectF(cx - r * 0.95f, cy - r * 0.72f, cx + r * 0.95f, cy + r * 0.72f)
                    canvas.drawRoundRect(rect, r * 0.22f, r * 0.22f, strokePaint)
                    canvas.drawLine(cx - r * 0.48f, rect.top, cx - r * 0.48f, rect.bottom, strokePaint)
                    canvas.drawLine(cx + r * 0.48f, rect.top, cx + r * 0.48f, rect.bottom, strokePaint)
                    canvas.drawLine(rect.left, cy, cx - r * 0.48f, cy, strokePaint)
                    canvas.drawLine(cx + r * 0.48f, cy, rect.right, cy, strokePaint)
                }
                PlannerIcon.COMPASS -> {
                    canvas.drawCircle(cx, cy, r, strokePaint)
                    val needle = Path().apply {
                        moveTo(cx + r * 0.48f, cy - r * 0.48f)
                        lineTo(cx + r * 0.14f, cy + r * 0.14f)
                        lineTo(cx - r * 0.48f, cy + r * 0.48f)
                        lineTo(cx - r * 0.14f, cy - r * 0.14f)
                        close()
                    }
                    canvas.drawPath(needle, strokePaint)
                }
                PlannerIcon.ALERT_ROUTE -> {
                    val tri = Path().apply {
                        moveTo(cx, cy - r * 0.88f)
                        lineTo(cx + r * 0.96f, cy + r * 0.78f)
                        lineTo(cx - r * 0.96f, cy + r * 0.78f)
                        close()
                    }
                    canvas.drawPath(tri, strokePaint)
                    canvas.drawLine(cx, cy - r * 0.22f, cx, cy + r * 0.28f, strokePaint)
                    canvas.drawCircle(cx, cy + r * 0.54f, s * 0.045f, fillPaint)
                }
                PlannerIcon.HISTORY -> {
                    val arc = RectF(cx - r, cy - r, cx + r, cy + r)
                    canvas.drawArc(arc, -45f, 285f, false, strokePaint)
                    canvas.drawLine(cx, cy, cx, cy - r * 0.48f, strokePaint)
                    canvas.drawLine(cx, cy, cx + r * 0.36f, cy + r * 0.22f, strokePaint)
                }
                PlannerIcon.SHIELD -> {
                    val path = Path().apply {
                        moveTo(cx, cy - r * 0.95f)
                        lineTo(cx + r * 0.85f, cy - r * 0.58f)
                        lineTo(cx + r * 0.85f, cy + r * 0.08f)
                        quadTo(cx + r * 0.85f, cy + r * 0.72f, cx, cy + r * 0.98f)
                        quadTo(cx - r * 0.85f, cy + r * 0.72f, cx - r * 0.85f, cy + r * 0.08f)
                        lineTo(cx - r * 0.85f, cy - r * 0.58f)
                        close()
                    }
                    canvas.drawPath(path, strokePaint)
                }
                PlannerIcon.LAPTOP -> {
                    val screen = RectF(cx - r * 0.82f, cy - r * 0.65f, cx + r * 0.82f, cy + r * 0.38f)
                    canvas.drawRoundRect(screen, r * 0.16f, r * 0.16f, strokePaint)
                    canvas.drawLine(cx - r * 1.05f, cy + r * 0.65f, cx + r * 1.05f, cy + r * 0.65f, strokePaint)
                }
                PlannerIcon.EYE -> {
                    val path = Path().apply {
                        moveTo(cx - r * 1.02f, cy)
                        quadTo(cx, cy - r * 0.85f, cx + r * 1.02f, cy)
                        quadTo(cx, cy + r * 0.85f, cx - r * 1.02f, cy)
                        close()
                    }
                    canvas.drawPath(path, strokePaint)
                    canvas.drawCircle(cx, cy, r * 0.30f, fillPaint)
                }
                PlannerIcon.EARBUDS -> {
                    val arc = RectF(cx - r * 0.82f, cy - r * 0.82f, cx + r * 0.82f, cy + r * 0.82f)
                    canvas.drawArc(arc, 180f, 180f, false, strokePaint)
                    canvas.drawRoundRect(RectF(cx - r * 0.95f, cy - r * 0.05f, cx - r * 0.45f, cy + r * 0.72f), r * 0.18f, r * 0.18f, strokePaint)
                    canvas.drawRoundRect(RectF(cx + r * 0.45f, cy - r * 0.05f, cx + r * 0.95f, cy + r * 0.72f), r * 0.18f, r * 0.18f, strokePaint)
                }
                PlannerIcon.AUDIO -> {
                    canvas.drawLine(cx - r * 0.72f, cy - r * 0.25f, cx - r * 0.72f, cy + r * 0.25f, strokePaint)
                    canvas.drawLine(cx - r * 0.24f, cy - r * 0.65f, cx - r * 0.24f, cy + r * 0.65f, strokePaint)
                    canvas.drawLine(cx + r * 0.24f, cy - r * 0.45f, cx + r * 0.24f, cy + r * 0.45f, strokePaint)
                    canvas.drawLine(cx + r * 0.72f, cy - r * 0.20f, cx + r * 0.72f, cy + r * 0.20f, strokePaint)
                }
            }
        }
    }

    /**
     * Theme-aware activity detail dialog showing complete scheduling, AI review,
     * sync, and reconciliation audit data without crowding the main daily timeline.
     */
    fun showTimelineDetailsDialog(
        context: Context,
        entry: ScheduleTasksState.TimelineEntry,
        onPrimaryAction: (() -> Unit)? = null,
        onSecondaryAction: (() -> Unit)? = null
    ) {
        val pal = EverydayTropicalTheme.palette(context)
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor(pal.modal))
            setPadding(dp(context, 20), dp(context, 18), dp(context, 20), dp(context, 14))
        }

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(context, 6) }
        }
        headerRow.addView(TextView(context).apply {
            text = entry.title
            tag = "editorial_serif"
            textSize = 18f
            typeface = EverydayTropicalTheme.serifBold(context)
            setTextColor(Color.parseColor(pal.textPrimary))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        headerRow.addView(createStatusPill(context, pal, entry.statusLabel, entry.tone))
        container.addView(headerRow)

        container.addView(TextView(context).apply {
            text = entry.timeRangeLabel
            textSize = 12.5f
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(pal.accentGold))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(context, 6) }
        })

        if (entry.shortDescription.isNotBlank()) {
            container.addView(TextView(context).apply {
                text = entry.shortDescription
                textSize = 13f
                typeface = EverydayTropicalTheme.sansRegular(context)
                setTextColor(Color.parseColor(pal.textSecondary))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(context, 10) }
            })
        }

        container.addView(createHairlineDivider(context, pal, verticalMarginDp = 6))

        entry.detailLines.forEach { (label, value) ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(context, 6) }
            }
            row.addView(TextView(context).apply {
                text = label
                textSize = 11.5f
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(pal.textSecondary))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.42f)
            })
            row.addView(TextView(context).apply {
                text = value
                textSize = 12f
                typeface = EverydayTropicalTheme.sansRegular(context)
                setTextColor(Color.parseColor(pal.textPrimary))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.58f)
            })
            container.addView(row)
        }

        val builder = AlertDialog.Builder(context)
            .setView(container)
            .setNegativeButton("Close", null)

        if (onPrimaryAction != null && !entry.primaryActionLabel.isNullOrBlank()) {
            builder.setPositiveButton(entry.primaryActionLabel) { _, _ -> onPrimaryAction() }
        }
        if (onSecondaryAction != null && !entry.secondaryActionLabel.isNullOrBlank()) {
            builder.setNeutralButton(entry.secondaryActionLabel) { _, _ -> onSecondaryAction() }
        }
        val dialog = builder.create()
        dialog.show()
        EverydayTropicalTheme.styleThemeDialog(context, dialog)
    }
}
