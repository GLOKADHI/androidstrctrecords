@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Horizontally scrollable contextual quick-question chips rendered above the message composer.
 *
 * Uses [setClipToPadding] = false with generous end padding so the final chip is never clipped.
 */
class GeminiHelpSuggestionStrip(
    context: Context,
    private val onPromptSelected: (String) -> Unit
) : HorizontalScrollView(context) {

    private val row: LinearLayout
    private var currentPrompts: List<String> = emptyList()

    init {
        tag = "gemini_chat_suggested_prompts"
        isHorizontalScrollBarEnabled = false
        clipToPadding = false
        overScrollMode = OVER_SCROLL_IF_CONTENT_SCROLLS
        setPadding(dp(14f), dp(2f), dp(20f), dp(6f))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )

        row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipToPadding = false
        }
        addView(row, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    fun render(prompts: List<String>) {
        currentPrompts = prompts
        row.removeAllViews()
        val p = EverydayTropicalTheme.palette(context)

        prompts.forEachIndexed { idx, promptText ->
            val chip = TextView(context).apply {
                text = promptText
                textSize = 12.5f
                typeface = EverydayTropicalTheme.sansBold(context)
                tag = "gemini_chat_prompt_$idx"
                setTextColor(Color.parseColor(p.textPrimary))
                minHeight = dp(40f)
                gravity = Gravity.CENTER_VERTICAL
                maxLines = 1
                isSingleLine = true
                background = GradientDrawable().apply {
                    cornerRadius = dpF(99f)
                    setColor(Color.parseColor(if (p.isLight) p.surfaceAlt else p.surfaceForest))
                    setStroke(dp(1f), Color.parseColor(p.border))
                }
                setPadding(dp(14f), dp(8f), dp(14f), dp(8f))
                val isLast = idx == prompts.lastIndex
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    rightMargin = if (isLast) dp(6f) else dp(8f)
                }
                setOnClickListener { onPromptSelected(promptText) }
            }
            row.addView(chip)
        }
    }

    fun applyTheme() {
        render(currentPrompts)
    }

    private fun dpF(v: Float): Float = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics
    )

    private fun dp(v: Float): Int = dpF(v).toInt().coerceAtLeast(1)
}
