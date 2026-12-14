@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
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
 * Themed backend-synced Chat History panel inside StrictRecords Assistant.
 *
 * Shows conversation title, last message preview, updated timestamp, sync indicator,
 * "+ New" conversation action, and Delete action with confirmation dialog.
 */
class GeminiHelpHistoryPanel(
    context: Context,
    private val userId: String,
    private val onBackClick: () -> Unit,
    private val onNewConversationClick: () -> Unit,
    private val onSelectConversation: (GeminiHelpChatModels.ChatConversation) -> Unit,
    private val onDeleteConversation: (GeminiHelpChatModels.ChatConversation) -> Unit
) : LinearLayout(context) {

    private val listContainer: LinearLayout
    private val syncStatusTv: TextView
    private var activeConversationId: String = ""

    init {
        orientation = VERTICAL
        tag = "gemini_chat_history_panel"
        visibility = GONE
        layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)

        val p = EverydayTropicalTheme.palette(context)
        setBackgroundColor(Color.parseColor(p.modal))

        // History toolbar
        val bar = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14f), dp(10f), dp(14f), dp(10f))
        }
        bar.addView(TextView(context).apply {
            text = "← Chat"
            textSize = 13f
            typeface = EverydayTropicalTheme.sansBold(context)
            tag = "gemini_history_back_btn"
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
            text = "Chat History"
            textSize = 16f
            typeface = EverydayTropicalTheme.serifBold(context)
            setTextColor(Color.parseColor(p.textPrimary))
        })
        syncStatusTv = TextView(context).apply {
            text = "Synced with StrictRecords backend"
            textSize = 11f
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(p.textDim))
        }
        titleCol.addView(syncStatusTv)
        bar.addView(titleCol)

        bar.addView(TextView(context).apply {
            text = "+ New Chat"
            tag = "gemini_history_new_btn"
            contentDescription = "Start a new conversation"
            textSize = 12.5f
            typeface = EverydayTropicalTheme.sansBold(context)
            minHeight = dp(48f)
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                cornerRadius = dpF(99f)
                setColor(Color.parseColor(if (p.isLight) p.green else "#2D6147"))
            }
            setPadding(dp(14f), dp(8f), dp(14f), dp(8f))
            setOnClickListener { onNewConversationClick() }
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
        val scroll = ScrollView(context).apply {
            isFillViewport = true
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            addView(listContainer)
        }
        addView(scroll)
    }

    fun refresh(currentConversationId: String, remoteSyncStateText: String? = null) {
        activeConversationId = currentConversationId
        if (!remoteSyncStateText.isNullOrBlank()) {
            syncStatusTv.text = remoteSyncStateText
        }
        listContainer.removeAllViews()
        val p = EverydayTropicalTheme.palette(context)
        val convs = GeminiHelpChatStore.getInstance(context).listConversations(userId)

        if (convs.isEmpty()) {
            listContainer.addView(TextView(context).apply {
                text = "No past conversations yet.\nTap + New Chat or ask a question below to begin."
                textSize = 13.5f
                typeface = EverydayTropicalTheme.sansRegular(context)
                setTextColor(Color.parseColor(p.textSecondary))
                setLineSpacing(dpF(2f), 1.15f)
                setPadding(dp(4f), dp(16f), dp(4f), dp(16f))
            })
            return
        }

        convs.forEach { conv ->
            listContainer.addView(buildHistoryRow(p, conv))
        }
    }

    private fun buildHistoryRow(
        p: EverydayTropicalTheme.TropicalPalette,
        conv: GeminiHelpChatModels.ChatConversation
    ): LinearLayout {
        val isActive = conv.conversationId == activeConversationId
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            tag = "gemini_history_item_${conv.conversationId}"
            setPadding(dp(14f), dp(12f), dp(8f), dp(12f))
            background = GradientDrawable().apply {
                cornerRadius = dpF(14f)
                setColor(Color.parseColor(if (isActive) (if (p.isLight) p.greenSoft else p.surfaceForest) else p.surfaceSolid))
                setStroke(dp(1f), Color.parseColor(if (isActive) p.borderFocus else p.border))
            }
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(10f)
            }
            setOnClickListener { onSelectConversation(conv) }
        }

        val col = LinearLayout(context).apply {
            orientation = VERTICAL
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(8f)
            }
        }

        val titleLine = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleLine.addView(TextView(context).apply {
            text = conv.title
            textSize = 14f
            typeface = EverydayTropicalTheme.sansBold(context)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(Color.parseColor(p.textPrimary))
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        if (isActive) {
            titleLine.addView(TextView(context).apply {
                text = "Active"
                textSize = 10.5f
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(if (p.isLight) p.green else p.accentGold))
                setPadding(dp(8f), 0, 0, 0)
            })
        }
        col.addView(titleLine)

        val previewText = conv.lastMessagePreview.ifBlank {
            conv.unsentDraft.takeIf { it.isNotBlank() }?.let { "Draft: $it" } ?: "No messages yet"
        }
        col.addView(TextView(context).apply {
            text = previewText
            textSize = 12.5f
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(p.textSecondary))
            setPadding(0, dp(3f), 0, 0)
        })

        val ts = SimpleDateFormat("MMM d, h:mm a", Locale.US).format(Date(conv.updatedAtMs))
        val syncLabel = if (conv.syncStatus == "SYNCED") "Synced" else "Pending sync"
        col.addView(TextView(context).apply {
            text = "$ts · $syncLabel · ${conv.screenContext.displayTitle}"
            textSize = 11f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(p.textDim))
            setPadding(0, dp(4f), 0, 0)
        })
        row.addView(col)

        // Delete button with confirmation dialog (>=48dp touch target)
        val deleteBtn = FrameLayout(context).apply {
            tag = "gemini_history_delete_${conv.conversationId}"
            contentDescription = "Delete conversation ${conv.title}"
            isClickable = true
            isFocusable = true
            minimumWidth = dp(48f)
            minimumHeight = dp(48f)
            layoutParams = LayoutParams(dp(48f), dp(48f))
            addView(TrashVectorIcon(context, Color.parseColor(p.error)).apply {
                layoutParams = FrameLayout.LayoutParams(dp(18f), dp(18f), Gravity.CENTER)
            })
            setOnClickListener {
                AlertDialog.Builder(context)
                    .setTitle("Delete Conversation?")
                    .setMessage("Delete \"${conv.title}\" from your synchronized chat history?")
                    .setPositiveButton("Delete") { _, _ ->
                        onDeleteConversation(conv)
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        }
        row.addView(deleteBtn)

        return row
    }

    private fun dpF(v: Float): Float = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics
    )

    private fun dp(v: Float): Int = dpF(v).toInt().coerceAtLeast(1)

    private class TrashVectorIcon(context: Context, tint: Int) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = tint
        }
        private val rect = RectF()

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            paint.strokeWidth = minOf(w, h) * 0.11f
            // Top lid
            canvas.drawLine(w * 0.20f, h * 0.28f, w * 0.80f, h * 0.28f, paint)
            canvas.drawLine(w * 0.38f, h * 0.16f, w * 0.62f, h * 0.16f, paint)
            // Body
            rect.set(w * 0.26f, h * 0.28f, w * 0.74f, h * 0.86f)
            canvas.drawRoundRect(rect, w * 0.08f, w * 0.08f, paint)
            // Slats
            canvas.drawLine(w * 0.42f, h * 0.44f, w * 0.42f, h * 0.72f, paint)
            canvas.drawLine(w * 0.58f, h * 0.44f, w * 0.58f, h * 0.72f, paint)
        }
    }
}
