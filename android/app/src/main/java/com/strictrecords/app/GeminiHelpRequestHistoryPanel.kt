@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Interactive Request History & Admin Approval panel inside StrictRecords Assistant.
 *
 * Displays all permission, Gym Mode, Music, YouTube, Instagram, and Marketplace purchase requests
 * with live status badges, requested duration, submission date, decision reason, and transaction ID.
 */
class GeminiHelpRequestHistoryPanel(
    context: Context,
    private val onBackClick: () -> Unit,
    private val onRefreshClick: () -> Unit,
    private val onAdminDecide: (requestId: String, decision: String, adminPin: String, reason: String) -> Unit
) : LinearLayout(context) {

    private val listContainer: LinearLayout
    private val syncStatusTv: TextView

    init {
        orientation = VERTICAL
        tag = "gemini_chat_requests_panel"
        visibility = GONE
        layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)

        val p = EverydayTropicalTheme.palette(context)
        setBackgroundColor(Color.parseColor(p.modal))

        val bar = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14f), dp(10f), dp(14f), dp(10f))
        }
        bar.addView(TextView(context).apply {
            text = "← Chat"
            textSize = 13f
            typeface = EverydayTropicalTheme.sansBold(context)
            tag = "gemini_requests_back_btn"
            minHeight = dp(48f)
            gravity = Gravity.CENTER_VERTICAL
            setTextColor(Color.parseColor(p.textPrimary))
            setPadding(0, 0, dp(12f), 0)
            setOnClickListener { onBackClick() }
        })

        val titleCol = LinearLayout(context).apply {
            orientation = VERTICAL
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(context).apply {
            text = "Request History"
            textSize = 16f
            typeface = EverydayTropicalTheme.serifBold(context)
            setTextColor(Color.parseColor(p.textPrimary))
        })
        syncStatusTv = TextView(context).apply {
            text = "Permission, mode & Coin transactions"
            textSize = 11f
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(p.textDim))
        }
        titleCol.addView(syncStatusTv)
        bar.addView(titleCol)

        bar.addView(TextView(context).apply {
            text = "↻ Sync"
            tag = "gemini_requests_refresh_btn"
            textSize = 12f
            typeface = EverydayTropicalTheme.sansBold(context)
            minHeight = dp(40f)
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor(if (p.isLight) p.green else p.accentGold))
            background = GradientDrawable().apply {
                cornerRadius = dpF(99f)
                setColor(Color.parseColor(if (p.isLight) p.greenSoft else p.surfaceForest))
                setStroke(dp(1f), Color.parseColor(p.border))
            }
            setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
            setOnClickListener { onRefreshClick() }
        })
        addView(bar)

        addView(View(context).apply {
            setBackgroundColor(Color.parseColor(p.border))
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1f))
        })

        listContainer = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(14f), dp(12f), dp(14f), dp(16f))
        }
        addView(ScrollView(context).apply {
            isFillViewport = true
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            addView(listContainer)
        })
    }

    fun refresh(
        records: List<GeminiHelpChatModels.AssistantRequestRecord>,
        syncLabel: String? = null
    ) {
        if (!syncLabel.isNullOrBlank()) syncStatusTv.text = syncLabel
        listContainer.removeAllViews()
        val p = EverydayTropicalTheme.palette(context)

        if (records.isEmpty()) {
            listContainer.addView(TextView(context).apply {
                text = "No requests recorded yet.\nAsk Gemini to activate Gym Mode, check Music, unlock Instagram/YouTube, or request temporary access."
                textSize = 13.5f
                typeface = EverydayTropicalTheme.sansRegular(context)
                setTextColor(Color.parseColor(p.textSecondary))
                setLineSpacing(dpF(2f), 1.15f)
                setPadding(dp(4f), dp(16f), dp(4f), dp(16f))
            })
            return
        }

        records.forEach { rec ->
            listContainer.addView(buildRequestCard(p, rec))
        }
    }

    private fun buildRequestCard(
        p: EverydayTropicalTheme.TropicalPalette,
        rec: GeminiHelpChatModels.AssistantRequestRecord
    ): LinearLayout {
        val (badgeFg, badgeBg) = statusColors(p, rec.approvalStatus)
        val card = LinearLayout(context).apply {
            orientation = VERTICAL
            tag = "gemini_request_item_${rec.requestId}"
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
            background = GradientDrawable().apply {
                cornerRadius = dpF(14f)
                setColor(Color.parseColor(p.surfaceSolid))
                setStroke(dp(1f), Color.parseColor(p.border))
            }
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(10f)
            }
        }

        val topRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val targetLabel = rec.requestedTarget.ifBlank { rec.intentCategory.wireKey }.replace('_', ' ')
        topRow.addView(TextView(context).apply {
            text = "${rec.actionType.replace('_', ' ')} · $targetLabel"
            textSize = 13f
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(p.textPrimary))
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(8f) }
        })
        topRow.addView(TextView(context).apply {
            text = rec.approvalStatus.displayLabel
            textSize = 11f
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(badgeFg))
            background = GradientDrawable().apply {
                cornerRadius = dpF(99f)
                setColor(Color.parseColor(badgeBg))
            }
            setPadding(dp(9f), dp(3f), dp(9f), dp(3f))
        })
        card.addView(topRow)

        val dateText = SimpleDateFormat("MMM d, h:mm a", Locale.US).format(Date(rec.createdAtMs))
        val durText = rec.requestedDurationMinutes?.let { " · ${it} min" } ?: ""
        card.addView(TextView(context).apply {
            text = "$dateText$durText · ID ${rec.requestId.take(16)}"
            textSize = 11.5f
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(p.textDim))
            setPadding(0, dp(3f), 0, 0)
        })

        if (rec.decisionReason.isNotBlank()) {
            card.addView(TextView(context).apply {
                text = rec.decisionReason
                textSize = 12.5f
                typeface = EverydayTropicalTheme.sansRegular(context)
                setTextColor(Color.parseColor(p.textSecondary))
                setLineSpacing(dpF(2f), 1.12f)
                setPadding(0, dp(5f), 0, 0)
            })
        }

        if (rec.transactionId.isNotBlank()) {
            card.addView(TextView(context).apply {
                text = "Transaction ID: ${rec.transactionId}"
                textSize = 11f
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(p.teal))
                setPadding(0, dp(4f), 0, 0)
            })
        }

        if (rec.approvalStatus == GeminiHelpChatModels.ActionStatus.AWAITING_APPROVAL) {
            val adminBtn = TextView(context).apply {
                text = "Admin Review (PIN)"
                tag = "gemini_request_admin_review_${rec.requestId}"
                textSize = 11.5f
                typeface = EverydayTropicalTheme.sansBold(context)
                minHeight = dp(38f)
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor(p.accentGold))
                background = GradientDrawable().apply {
                    cornerRadius = dpF(99f)
                    setColor(Color.parseColor(p.accentGoldSoft))
                    setStroke(dp(1f), Color.parseColor(p.accentGold))
                }
                setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
                layoutParams = LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(8f)
                }
                setOnClickListener { openAdminReviewDialog(rec) }
            }
            card.addView(adminBtn)
        }
        return card
    }

    private fun openAdminReviewDialog(rec: GeminiHelpChatModels.AssistantRequestRecord) {
        val wrap = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(20f), dp(12f), dp(20f), dp(4f))
        }
        val pinInput = EditText(context).apply {
            hint = "Enter Administrator PIN"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        }
        val noteInput = EditText(context).apply {
            hint = "Decision reason (optional)"
        }
        wrap.addView(pinInput)
        wrap.addView(noteInput)

        AlertDialog.Builder(context)
            .setTitle("Administrator Approval Required")
            .setMessage("Review ${rec.requestedTarget.titlecase()} request (${rec.requestedDurationMinutes ?: 15} min):\n\"${rec.explanation}\"")
            .setView(wrap)
            .setPositiveButton("Approve") { _, _ ->
                onAdminDecide(rec.requestId, "APPROVED", pinInput.text.toString().trim(), noteInput.text.toString().trim())
            }
            .setNegativeButton("Deny") { _, _ ->
                onAdminDecide(rec.requestId, "DENIED", pinInput.text.toString().trim(), noteInput.text.toString().trim())
            }
            .setNeutralButton("Cancel", null)
            .show()
    }

    private fun String.titlecase(): String = lowercase().replaceFirstChar { it.uppercase() }

    private fun statusColors(
        p: EverydayTropicalTheme.TropicalPalette,
        status: GeminiHelpChatModels.ActionStatus
    ): Pair<String, String> = when (status) {
        GeminiHelpChatModels.ActionStatus.APPROVED,
        GeminiHelpChatModels.ActionStatus.ACTIVATED,
        GeminiHelpChatModels.ActionStatus.PURCHASE_SUCCESSFUL -> p.green to p.greenSoft
        GeminiHelpChatModels.ActionStatus.AWAITING_APPROVAL,
        GeminiHelpChatModels.ActionStatus.REQUEST_SUBMITTED,
        GeminiHelpChatModels.ActionStatus.PENDING_SYNC,
        GeminiHelpChatModels.ActionStatus.PENDING_VALIDATION,
        GeminiHelpChatModels.ActionStatus.PENDING_REVIEW,
        GeminiHelpChatModels.ActionStatus.NEEDS_REVIEW,
        GeminiHelpChatModels.ActionStatus.NEEDS_INFO,
        GeminiHelpChatModels.ActionStatus.NEEDS_CLARIFICATION,
        GeminiHelpChatModels.ActionStatus.PREVIEW,
        GeminiHelpChatModels.ActionStatus.AWAITING_CONFIRMATION -> p.amber to p.amberSoft
        GeminiHelpChatModels.ActionStatus.DENIED,
        GeminiHelpChatModels.ActionStatus.REJECTED,
        GeminiHelpChatModels.ActionStatus.BACKEND_UNAVAILABLE,
        GeminiHelpChatModels.ActionStatus.PURCHASE_FAILED,
        GeminiHelpChatModels.ActionStatus.EXPIRED -> p.error to p.errorSoft
        else -> p.textSecondary to p.surfaceAlt
    }

    private fun dpF(v: Float): Float = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics
    )

    private fun dp(v: Float): Int = dpF(v).toInt().coerceAtLeast(1)
}
