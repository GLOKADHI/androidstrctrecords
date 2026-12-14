@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import android.graphics.Color
import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView

/**
 * Applies a subtle blur over captured evidence previews while background upload or
 * AI analysis is active, displaying real pipeline stages without blocking navigation.
 */
object ProcessingBlurOverlayHelper {

    fun stageDisplayText(state: String?, currentStage: String? = null): String {
        val st = state.orEmpty().uppercase()
        val stage = currentStage.orEmpty().uppercase()
        return when {
            st in setOf("CREATED", "SAVED_LOCALLY", "PREPARING_SUBMISSION", "SAVED_LOCALLY_PENDING_UPLOAD") ->
                "Saved locally · Queued for upload…"
            st in setOf("QUEUED", "UPLOADING", "UPLOAD_IN_PROGRESS", "UPLOAD_PAUSED", "UPLOAD_RETRY_PENDING") ->
                "Uploading evidence…"
            st in setOf("UPLOADED", "SERVER_PROCESSING", "AI_VALIDATION_PENDING", "SUBMITTED_PENDING_EVALUATION") ->
                "Uploaded · Analysing evidence…"
            st in setOf("AI_VALIDATING", "EVALUATING") || stage.contains("AI_VALIDATION") ->
                "Analysing evidence…"
            st == "POINTS_TRANSACTION_PENDING" ->
                "Validation completed · Updating points…"
            st in setOf("APPROVED", "VERIFIED", "POINTS_CREDITED", "COMPLETED") ->
                "Validation completed · Synchronized"
            st == "REJECTED" -> "Validation completed · Rejected"
            st in setOf("MANUAL_REVIEW", "FLAGGED_FOR_REVIEW") -> "Manual review required"
            st == "RETRYABLE_FAILURE" -> "Saved locally · Retry queued"
            else -> "Analysing evidence…"
        }
    }

    /** Wraps or updates a FrameLayout overlay over [contentView] when [isProcessing] is true. */
    fun applyOverlay(
        context: Context,
        container: FrameLayout,
        contentView: View,
        isProcessing: Boolean,
        statusText: String,
        subText: String = "Runs in background — you can leave this screen."
    ) {
        val overlayTag = "strict_processing_blur_overlay"
        val existingOverlay = container.findViewWithTag<View>(overlayTag)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            contentView.setRenderEffect(
                if (isProcessing) RenderEffect.createBlurEffect(18f, 18f, Shader.TileMode.CLAMP) else null
            )
        } else {
            contentView.alpha = if (isProcessing) 0.42f else 1.0f
        }

        if (!isProcessing) {
            existingOverlay?.visibility = View.GONE
            return
        }

        val p = EverydayTropicalTheme.palette(context)
        val overlay = (existingOverlay as? LinearLayout) ?: LinearLayout(context).apply {
            tag = overlayTag
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#B8091812"))
            val pad = (14 * context.resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
            isClickable = false
            isFocusable = false
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )

            addView(ProgressBar(context).apply {
                tag = "blur_spinner"
                isIndeterminate = true
                val sz = (28 * context.resources.displayMetrics.density).toInt()
                layoutParams = LinearLayout.LayoutParams(sz, sz).apply {
                    bottomMargin = (8 * context.resources.displayMetrics.density).toInt()
                }
            })
            addView(TextView(context).apply {
                tag = "blur_title"
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(p.green))
            })
            addView(TextView(context).apply {
                tag = "blur_sub"
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                typeface = EverydayTropicalTheme.sansRegular(context)
                setTextColor(Color.parseColor(p.textSecondary))
                setPadding(0, (4 * context.resources.displayMetrics.density).toInt(), 0, 0)
            })
            container.addView(this)
        }

        overlay.visibility = View.VISIBLE
        overlay.findViewWithTag<TextView>("blur_title")?.text = statusText
        overlay.findViewWithTag<TextView>("blur_sub")?.text = subText
    }
}
