@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Welcome introduction & 7 interactive quick-action cards for StrictRecords Assistant.
 *
 * Every card is functional—either routing a contextual query (automatically attaching the matching
 * owned proof when relevant) or opening the target StrictRecords section via [onOpenScreen].
 */
class GeminiHelpWelcomeSection(
    context: Context,
    private val supportsScreenNavigation: Boolean,
    private val onQuickActionSelected: (GeminiHelpChatModels.QuickActionCardModel) -> Unit,
    private val onOpenScreen: (GeminiHelpChatModels.ScreenContext) -> Unit
) : LinearLayout(context) {

    init {
        orientation = VERTICAL
        tag = "gemini_chat_welcome_section"
        layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        render()
    }

    fun render() {
        removeAllViews()
        val p = EverydayTropicalTheme.palette(context)

        // Hero Welcome Card
        val hero = LinearLayout(context).apply {
            orientation = VERTICAL
            tag = "gemini_chat_welcome_card"
            setPadding(dp(16f), dp(16f), dp(16f), dp(16f))
            background = GradientDrawable().apply {
                cornerRadius = dpF(16f)
                setColor(Color.parseColor(if (p.isLight) p.greenSoft else p.surfaceForest))
                setStroke(dp(1f), Color.parseColor(p.border))
            }
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(12f)
            }
        }

        hero.addView(TextView(context).apply {
            text = "How can I help you?"
            tag = "gemini_welcome_headline"
            textSize = 19f
            typeface = EverydayTropicalTheme.serifBold(context)
            setTextColor(Color.parseColor(p.textPrimary))
        })

        hero.addView(TextView(context).apply {
            text = "Hi! I can help manage your StrictRecords routines, bookings, proofs, schedules, points and temporary access. Tell me what you need."
            tag = "gemini_welcome_description"
            textSize = 13.5f
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(p.textSecondary))
            setLineSpacing(dpF(2.5f), 1.15f)
            setPadding(0, dp(6f), 0, 0)
        })
        addView(hero)

        addView(TextView(context).apply {
            text = "Quick Help Topics"
            textSize = 12f
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(p.textDim))
            setPadding(dp(4f), dp(2f), dp(4f), dp(8f))
        })

        // 7 Interactive Quick-Action Cards
        GeminiHelpContextBuilder.buildQuickActionCards().forEach { card ->
            addView(buildQuickActionCard(p, card))
        }
    }

    private fun buildQuickActionCard(
        p: EverydayTropicalTheme.TropicalPalette,
        card: GeminiHelpChatModels.QuickActionCardModel
    ): LinearLayout {
        val (accentHex, iconBgHex) = when (card.iconType) {
            GeminiHelpChatModels.QuickActionIcon.PROOF_STATUS -> p.green to p.greenSoft
            GeminiHelpChatModels.QuickActionIcon.REJECTED_HELP -> p.error to p.errorSoft
            GeminiHelpChatModels.QuickActionIcon.PENDING_EXPLAIN -> p.amber to p.amberSoft
            GeminiHelpChatModels.QuickActionIcon.POINTS_TRACE -> p.accentGold to p.accentGoldSoft
            GeminiHelpChatModels.QuickActionIcon.WINDOWS_DEVICE ->
                (if (p.isLight) "#4964DC" else "#8CA3FF") to (if (p.isLight) "#EAEDFE" else "#1D2647")
            GeminiHelpChatModels.QuickActionIcon.REWARDS_COINS -> p.teal to p.tealSoft
            GeminiHelpChatModels.QuickActionIcon.SCHEDULE_TASKS -> p.green to p.greenSoft
        }

        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            tag = "gemini_quick_action_${card.id}"
            contentDescription = "${card.title}: ${card.description}"
            isClickable = true
            isFocusable = true
            minimumHeight = dp(60f)
            setPadding(dp(12f), dp(11f), dp(12f), dp(11f))
            background = GradientDrawable().apply {
                cornerRadius = dpF(14f)
                setColor(Color.parseColor(p.surfaceSolid))
                setStroke(dp(1f), Color.parseColor(p.border))
            }
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8f)
            }
            setOnClickListener { onQuickActionSelected(card) }
        }

        // Uniform 38dp botanical vector icon badge
        val iconWrap = FrameLayout(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor(iconBgHex))
            }
            layoutParams = LayoutParams(dp(38f), dp(38f)).apply { rightMargin = dp(12f) }
            addView(QuickActionVectorIcon(context, card.iconType, Color.parseColor(accentHex)).apply {
                layoutParams = FrameLayout.LayoutParams(dp(20f), dp(20f), Gravity.CENTER)
            })
        }
        row.addView(iconWrap)

        // Title + concise explanation
        val textCol = LinearLayout(context).apply {
            orientation = VERTICAL
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(8f)
            }
        }
        textCol.addView(TextView(context).apply {
            text = card.title
            textSize = 14f
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(p.textPrimary))
        })
        textCol.addView(TextView(context).apply {
            text = card.description
            textSize = 12f
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(p.textSecondary))
            setLineSpacing(dpF(1.5f), 1.08f)
            setPadding(0, dp(2f), 0, 0)
        })
        row.addView(textCol)

        // Direct navigation action on navigation-capable cards (Windows, Rewards, Schedule)
        val target = card.targetScreen
        if (target != null && supportsScreenNavigation) {
            row.addView(TextView(context).apply {
                text = "Open"
                tag = "gemini_quick_action_open_${card.id}"
                contentDescription = "Open ${target.displayTitle}"
                textSize = 11.5f
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(accentHex))
                minHeight = dp(48f)
                minWidth = dp(48f)
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    cornerRadius = dpF(99f)
                    setColor(Color.parseColor(iconBgHex))
                }
                setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
                setOnClickListener { onOpenScreen(target) }
            })
        } else {
            row.addView(TextView(context).apply {
                text = "›"
                textSize = 18f
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(p.textDim))
                setPadding(dp(4f), 0, dp(2f), 0)
            })
        }

        return row
    }

    private fun dpF(v: Float): Float = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics
    )

    private fun dp(v: Float): Int = dpF(v).toInt().coerceAtLeast(1)

    private class QuickActionVectorIcon(
        context: Context,
        private val kind: GeminiHelpChatModels.QuickActionIcon,
        tint: Int
    ) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = tint
        }
        private val path = Path()
        private val rect = RectF()

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            paint.strokeWidth = minOf(w, h) * 0.11f

            when (kind) {
                GeminiHelpChatModels.QuickActionIcon.PROOF_STATUS -> {
                    rect.set(w * 0.16f, h * 0.16f, w * 0.84f, h * 0.84f)
                    canvas.drawOval(rect, paint)
                    path.reset()
                    path.moveTo(w * 0.34f, h * 0.52f)
                    path.lineTo(w * 0.46f, h * 0.64f)
                    path.lineTo(w * 0.68f, h * 0.38f)
                    canvas.drawPath(path, paint)
                }

                GeminiHelpChatModels.QuickActionIcon.REJECTED_HELP -> {
                    path.reset()
                    path.moveTo(w * 0.50f, h * 0.16f)
                    path.lineTo(w * 0.86f, h * 0.82f)
                    path.lineTo(w * 0.14f, h * 0.82f)
                    path.close()
                    canvas.drawPath(path, paint)
                    canvas.drawLine(w * 0.50f, h * 0.42f, w * 0.50f, h * 0.60f, paint)
                    canvas.drawPoint(w * 0.50f, h * 0.71f, paint)
                }

                GeminiHelpChatModels.QuickActionIcon.PENDING_EXPLAIN -> {
                    rect.set(w * 0.16f, h * 0.16f, w * 0.84f, h * 0.84f)
                    canvas.drawOval(rect, paint)
                    canvas.drawLine(w * 0.50f, h * 0.30f, w * 0.50f, h * 0.52f, paint)
                    canvas.drawLine(w * 0.50f, h * 0.52f, w * 0.66f, h * 0.62f, paint)
                }

                GeminiHelpChatModels.QuickActionIcon.POINTS_TRACE -> {
                    rect.set(w * 0.18f, h * 0.18f, w * 0.82f, h * 0.82f)
                    canvas.drawOval(rect, paint)
                    path.reset()
                    path.moveTo(w * 0.50f, h * 0.30f)
                    path.lineTo(w * 0.50f, h * 0.70f)
                    path.moveTo(w * 0.36f, h * 0.50f)
                    path.lineTo(w * 0.64f, h * 0.50f)
                    canvas.drawPath(path, paint)
                }

                GeminiHelpChatModels.QuickActionIcon.WINDOWS_DEVICE -> {
                    rect.set(w * 0.14f, h * 0.20f, w * 0.86f, h * 0.68f)
                    canvas.drawRoundRect(rect, w * 0.08f, w * 0.08f, paint)
                    canvas.drawLine(w * 0.34f, h * 0.82f, w * 0.66f, h * 0.82f, paint)
                    canvas.drawLine(w * 0.50f, h * 0.68f, w * 0.50f, h * 0.82f, paint)
                }

                GeminiHelpChatModels.QuickActionIcon.REWARDS_COINS -> {
                    path.reset()
                    path.moveTo(w * 0.50f, h * 0.16f)
                    path.lineTo(w * 0.82f, h * 0.50f)
                    path.lineTo(w * 0.50f, h * 0.84f)
                    path.lineTo(w * 0.18f, h * 0.50f)
                    path.close()
                    canvas.drawPath(path, paint)
                }

                GeminiHelpChatModels.QuickActionIcon.SCHEDULE_TASKS -> {
                    rect.set(w * 0.18f, h * 0.22f, w * 0.82f, h * 0.84f)
                    canvas.drawRoundRect(rect, w * 0.10f, w * 0.10f, paint)
                    canvas.drawLine(w * 0.18f, h * 0.40f, w * 0.82f, h * 0.40f, paint)
                    canvas.drawLine(w * 0.34f, h * 0.14f, w * 0.34f, h * 0.28f, paint)
                    canvas.drawLine(w * 0.66f, h * 0.14f, w * 0.66f, h * 0.28f, paint)
                }
            }
        }
    }
}
