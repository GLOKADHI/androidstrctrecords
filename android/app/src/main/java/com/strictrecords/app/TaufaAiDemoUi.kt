@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Redesigned AI Validation Demo UI (Part 3.3).
 * Runs inside [TropicalDesignComponents.bottomSheet], keeps real points untouched (DEMO),
 * prevents double submission with [isRunning], and never invents uncomputed confidence scores.
 */
object TaufaAiDemoUi {

    data class PhotoAttachment(
        val bytes: ByteArray,
        val name: String
    )

    interface AttachmentStore {
        fun list(): List<PhotoAttachment>
        fun removeAt(index: Int): PhotoAttachment?
        fun clear()
    }

    class SheetController(
        private val dialog: Dialog,
        private val refreshPreviewsBlock: () -> Unit
    ) {
        fun refreshPreviews() = refreshPreviewsBlock()
        fun dismiss() = dialog.dismiss()
        fun isShowing(): Boolean = dialog.isShowing
    }

    private fun dp(activity: Activity, value: Float): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value,
            activity.resources.displayMetrics
        ).toInt()

    fun show(
        activity: Activity,
        attachments: AttachmentStore,
        isRunning: AtomicBoolean,
        onAddPhoto: () -> Unit,
        onRunAnalysis: (
            category: String,
            description: String,
            checkDuplicate: Boolean,
            onResult: (TaufaAiValidator.UnifiedEvaluationResult) -> Unit
        ) -> Unit
    ): SheetController {
        val p = EverydayTropicalTheme.palette(activity)
        val categories = listOf("STUDY", "COLLEGE", "CODING", "PROJECT", "BATH", "GYM", "WAKE_UP")
        var selectedCategory = "STUDY"
        var checkDuplicate = true

        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            tag = "taufa_demo_root"
        }

        // 1. Explicit Demo Mode Notice Banner
        val demoBanner = TropicalDesignComponents.standardCard(
            activity,
            paddingDp = 14f,
            cornerDp = 14f,
            accentGoldBorder = true,
            bottomMarginDp = 14f
        ).apply {
            val top = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            top.addView(TropicalDesignComponents.statusIndicator(activity, "DEMO · No points changed", TropicalDesignComponents.BadgeTone.GOLD))
            addView(top)
            addView(TextView(activity).apply {
                text = "Runs local Gemma image validation against sample evidence. Real scores, rewards, and streak logs remain isolated."
                textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
                typeface = EverydayTropicalTheme.sansRegular(activity)
                setTextColor(Color.parseColor(p.textSecondary))
                setLineSpacing(dp(activity, 2f).toFloat(), 1f)
                setPadding(0, dp(activity, 8f), 0, 0)
            })
        }
        body.addView(demoBanner)

        // 2. Category Selector (wrapped multi-row cards — zero single-line overflow)
        body.addView(TextView(activity).apply {
            text = "Activity Category"
            textSize = EverydayTropicalTheme.Typography.CARD_TITLE_SP
            typeface = EverydayTropicalTheme.sansBold(activity)
            setTextColor(Color.parseColor(p.textPrimary))
            setPadding(0, 0, 0, dp(activity, 8f))
        })

        val categoryContainer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(activity, 14f) }
        }
        val catCards = mutableListOf<Pair<String, TextView>>()
        fun updateCategoryCards() {
            catCards.forEach { (cat, cardTv) ->
                val selected = cat == selectedCategory
                cardTv.setTextColor(Color.parseColor(if (selected) p.onForest else p.textPrimary))
                cardTv.background = TropicalDesignComponents.cardDrawable(
                    activity,
                    fillHex = if (selected) p.surfaceForest else p.surfaceAlt,
                    strokeHex = if (selected) p.accentGold else p.border,
                    cornerDp = 12f,
                    strokeWidthDp = if (selected) 1.5f else 1f
                )
            }
        }
        categories.chunked(3).forEach { rowCats ->
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(activity, 8f) }
            }
            rowCats.forEachIndexed { idx, cat ->
                val pretty = cat.replace("_", " ").lowercase(Locale.US)
                    .split(" ").joinToString(" ") { it.replaceFirstChar(Char::titlecase) }
                val btn = TextView(activity).apply {
                    text = pretty
                    textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
                    typeface = EverydayTropicalTheme.sansBold(activity)
                    tag = "taufa_demo_cat_$cat"
                    gravity = Gravity.CENTER
                    minimumHeight = dp(activity, 48f)
                    contentDescription = "Category $pretty"
                    setPadding(dp(activity, 10f), dp(activity, 10f), dp(activity, 10f), dp(activity, 10f))
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (idx < rowCats.size - 1) rightMargin = dp(activity, 8f)
                    }
                    isClickable = true
                    isFocusable = true
                    setOnClickListener {
                        selectedCategory = cat
                        updateCategoryCards()
                    }
                }
                catCards.add(cat to btn)
                row.addView(btn)
            }
            if (rowCats.size < 3) {
                repeat(3 - rowCats.size) {
                    row.addView(View(activity).apply {
                        layoutParams = LinearLayout.LayoutParams(0, 1, 1f).apply { leftMargin = dp(activity, 8f) }
                    })
                }
            }
            categoryContainer.addView(row)
        }
        updateCategoryCards()
        body.addView(categoryContainer)

        // 3. Multiline Description Input
        body.addView(TextView(activity).apply {
            text = "Activity Description"
            textSize = EverydayTropicalTheme.Typography.CARD_TITLE_SP
            typeface = EverydayTropicalTheme.sansBold(activity)
            setTextColor(Color.parseColor(p.textPrimary))
            setPadding(0, 0, 0, dp(activity, 8f))
        })
        val descInput = EditText(activity).apply {
            hint = "Describe the sample activity and what the photos should show..."
            tag = "taufa_demo_desc_input"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, EverydayTropicalTheme.Typography.BODY_SP)
            setTextColor(Color.parseColor(p.textPrimary))
            setHintTextColor(Color.parseColor(p.textDim))
            setPadding(dp(activity, 14f), dp(activity, 12f), dp(activity, 14f), dp(activity, 12f))
            background = TropicalDesignComponents.cardDrawable(activity, fillHex = p.surfaceAlt, strokeHex = p.border, cornerDp = 12f)
            minLines = 4
            gravity = Gravity.TOP or Gravity.START
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(activity, 14f) }
        }
        body.addView(descInput)

        // 4. Photo Attachment Area
        val photoStatusLabel = TextView(activity).apply {
            text = "Sample Photos (${attachments.list().size}/10)"
            textSize = EverydayTropicalTheme.Typography.CARD_TITLE_SP
            typeface = EverydayTropicalTheme.sansBold(activity)
            setTextColor(Color.parseColor(p.textPrimary))
            setPadding(0, 0, 0, dp(activity, 8f))
        }
        body.addView(photoStatusLabel)

        val previewsContainer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(activity, 12f) }
        }

        fun refreshPreviewsInternal() {
            val current = attachments.list()
            photoStatusLabel.text = "Sample Photos (${current.size}/10)"
            previewsContainer.removeAllViews()
            if (current.isEmpty()) {
                previewsContainer.addView(
                    TropicalDesignComponents.emptyState(
                        activity,
                        "No sample photos attached",
                        "Attach 1 to 10 sample photos using the Add Photo button."
                    )
                )
                return
            }
            current.forEachIndexed { index, item ->
                val card = TropicalDesignComponents.standardCard(
                    activity,
                    paddingDp = 12f,
                    cornerDp = 14f,
                    bottomMarginDp = 8f
                ).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val thumbTag = "taufa_demo_${index}_${item.name}:${item.bytes.size}"
                val thumb = ImageView(activity).apply {
                    tag = thumbTag
                    layoutParams = LinearLayout.LayoutParams(dp(activity, 60f), dp(activity, 60f)).apply {
                        rightMargin = dp(activity, 12f)
                    }
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    contentDescription = "Preview of ${item.name}"
                    background = TropicalDesignComponents.cardDrawable(activity, p.surfaceAlt, p.border, 10f)
                }
                card.addView(thumb)

                val infoCol = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        rightMargin = dp(activity, 8f)
                    }
                }
                infoCol.addView(TextView(activity).apply {
                    text = item.name
                    textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
                    typeface = EverydayTropicalTheme.sansBold(activity)
                    setTextColor(Color.parseColor(p.textPrimary))
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                })
                val sizeKb = (item.bytes.size / 1024).coerceAtLeast(1)
                val statusTv = TextView(activity).apply {
                    text = "Loading preview · ${sizeKb} KB"
                    textSize = EverydayTropicalTheme.Typography.METADATA_SP
                    typeface = EverydayTropicalTheme.monoRegular(activity)
                    tag = "telemetry_type"
                    setTextColor(Color.parseColor(p.green))
                    setPadding(0, dp(activity, 4f), 0, 0)
                }
                infoCol.addView(statusTv)
                card.addView(infoCol)

                val weakThumb = java.lang.ref.WeakReference(thumb)
                val weakStatus = java.lang.ref.WeakReference(statusTv)
                val uiHandler = Handler(Looper.getMainLooper())
                ResourceAwareTaskCoordinator.executeDbOrUi(
                    taskKey = "taufa_demo_thumb:$thumbTag",
                    priority = ResourceAwareTaskCoordinator.TaskPriority.P1_INTERACTIVE
                ) {
                    val bmp = ImageDecodeOptimizer.decodeDownsampledBytesBlocking(
                        sourceId = "taufa_demo_${item.name}",
                        bytes = item.bytes,
                        reqWidth = 180,
                        reqHeight = 180
                    )
                    uiHandler.post {
                        val iv = weakThumb.get()
                        if (iv != null && iv.tag == thumbTag && bmp != null && !bmp.isRecycled) {
                            iv.setImageBitmap(bmp)
                        }
                        weakStatus.get()?.text = if (bmp != null) "Loaded · ${sizeKb} KB" else "Bytes ready · ${sizeKb} KB"
                    }
                }

                card.addView(
                    TropicalDesignComponents.destructiveButton(activity, "Remove") {
                        val removed = attachments.removeAt(index)
                        refreshPreviewsInternal()
                        if (removed != null) {
                            Toast.makeText(activity, "Removed ${removed.name}", Toast.LENGTH_SHORT).show()
                        }
                    }.apply {
                        contentDescription = "Remove ${item.name}"
                    }
                )
                previewsContainer.addView(card)
            }
        }

        val photoBtnRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(activity, 10f) }
        }
        photoBtnRow.addView(
            TropicalDesignComponents.secondaryButton(activity, "Add Photo", accentGold = true) {
                onAddPhoto()
            }.apply {
                tag = "taufa_demo_add_photo_btn"
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.4f).apply {
                    rightMargin = dp(activity, 8f)
                }
            }
        )
        photoBtnRow.addView(
            TropicalDesignComponents.secondaryButton(activity, "Clear All") {
                attachments.clear()
                refreshPreviewsInternal()
            }.apply {
                tag = "taufa_demo_clear_photos_btn"
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
        )
        body.addView(photoBtnRow)
        body.addView(previewsContainer)
        refreshPreviewsInternal()

        // 5. Duplicate Evidence Toggle (>= 48dp touch area)
        val dupCard = TropicalDesignComponents.standardCard(
            activity,
            paddingDp = 14f,
            cornerDp = 14f,
            bottomMarginDp = 14f
        ).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(activity, 56f)
            tag = "taufa_demo_duplicate_toggle"
            isClickable = true
            isFocusable = true
        }
        val dupBadge = TropicalDesignComponents.statusIndicator(
            activity,
            "On",
            TropicalDesignComponents.BadgeTone.SUCCESS
        )
        val dupTextCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(activity, 10f)
            }
        }
        dupTextCol.addView(TextView(activity).apply {
            text = "Check Duplicate Evidence"
            textSize = EverydayTropicalTheme.Typography.BODY_SP
            typeface = EverydayTropicalTheme.sansBold(activity)
            setTextColor(Color.parseColor(p.textPrimary))
        })
        dupTextCol.addView(TextView(activity).apply {
            text = "Verify photos against each other and recent proof hashes"
            textSize = EverydayTropicalTheme.Typography.METADATA_SP
            typeface = EverydayTropicalTheme.sansRegular(activity)
            setTextColor(Color.parseColor(p.textSecondary))
            setPadding(0, dp(activity, 2f), 0, 0)
        })
        dupCard.addView(dupTextCol)
        dupCard.addView(dupBadge)

        fun updateDupToggleUi() {
            val idx = dupCard.indexOfChild(dupBadge)
            if (idx >= 0) {
                dupCard.removeViewAt(idx)
            }
            val updated = TropicalDesignComponents.statusIndicator(
                activity,
                if (checkDuplicate) "On" else "Off",
                if (checkDuplicate) TropicalDesignComponents.BadgeTone.SUCCESS else TropicalDesignComponents.BadgeTone.NEUTRAL
            )
            dupCard.addView(updated)
            dupCard.contentDescription = "Check Duplicate Evidence, ${if (checkDuplicate) "enabled" else "disabled"}"
        }
        // Keep clean mutable badge container
        dupCard.removeAllViews()
        dupCard.addView(dupTextCol)
        val dupBadgeHolder = FrameLayout(activity)
        dupBadgeHolder.addView(
            TropicalDesignComponents.statusIndicator(activity, "On", TropicalDesignComponents.BadgeTone.SUCCESS)
        )
        dupCard.addView(dupBadgeHolder)
        dupCard.setOnClickListener {
            checkDuplicate = !checkDuplicate
            dupBadgeHolder.removeAllViews()
            dupBadgeHolder.addView(
                TropicalDesignComponents.statusIndicator(
                    activity,
                    if (checkDuplicate) "On" else "Off",
                    if (checkDuplicate) TropicalDesignComponents.BadgeTone.SUCCESS else TropicalDesignComponents.BadgeTone.NEUTRAL
                )
            )
            dupCard.contentDescription = "Check Duplicate Evidence, ${if (checkDuplicate) "enabled" else "disabled"}"
        }
        body.addView(dupCard)

        // 6. Primary Run Analysis Button + Separate Results Section
        val resultHost = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            tag = "taufa_demo_results_host"
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(activity, 12f) }
        }
        resultHost.addView(
            TropicalDesignComponents.emptyState(
                activity,
                "Ready for Demo Analysis",
                "Select a category, describe your activity, attach photos, and tap Run Analysis."
            )
        )

        val runBtnContainer = FrameLayout(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(activity, 14f) }
        }
        fun renderRunButton(enabled: Boolean) {
            runBtnContainer.removeAllViews()
            runBtnContainer.addView(
                TropicalDesignComponents.primaryButton(
                    activity,
                    if (enabled) "Run Analysis" else "Analyzing on this phone...",
                    useGold = true,
                    enabled = enabled
                ) {
                    if (!isRunning.compareAndSet(false, true)) {
                        Toast.makeText(activity, "Validation is already in progress...", Toast.LENGTH_SHORT).show()
                        return@primaryButton
                    }
                    val desc = descInput.text.toString().trim()
                    if (desc.isBlank()) {
                        isRunning.set(false)
                        Toast.makeText(activity, "Please enter an activity description.", Toast.LENGTH_SHORT).show()
                        return@primaryButton
                    }
                    if (attachments.list().isEmpty()) {
                        isRunning.set(false)
                        Toast.makeText(activity, "Please attach at least one sample photo.", Toast.LENGTH_SHORT).show()
                        return@primaryButton
                    }

                    renderRunButton(enabled = false)
                    resultHost.removeAllViews()
                    resultHost.addView(TropicalDesignComponents.loadingState(activity, "Analyzing photos on this phone..."))

                    onRunAnalysis(selectedCategory, desc, checkDuplicate) { res ->
                        isRunning.set(false)
                        renderRunButton(enabled = true)
                        renderResult(activity, resultHost, res)
                    }
                }.apply { tag = "taufa_demo_run_btn" }
            )
        }
        renderRunButton(enabled = !isRunning.get())

        body.addView(runBtnContainer)
        body.addView(resultHost)

        val dialog = TropicalDesignComponents.bottomSheet(
            context = activity,
            title = "AI Validation Demo",
            subtitle = "On-device evaluator · Safe demo mode",
            bodyContent = body
        )
        return SheetController(dialog) {
            refreshPreviewsInternal()
        }
    }

    fun renderResult(
        activity: Activity,
        container: LinearLayout,
        res: TaufaAiValidator.UnifiedEvaluationResult
    ) {
        val p = EverydayTropicalTheme.palette(activity)
        container.removeAllViews()

        val card = TropicalDesignComponents.standardCard(
            activity,
            paddingDp = 16f,
            cornerDp = 16f,
            accentGoldBorder = true,
            bottomMarginDp = 4f
        )

        val statusTone = when (res.status) {
            "VALID" -> TropicalDesignComponents.BadgeTone.SUCCESS
            "INSUFFICIENT_EVIDENCE" -> TropicalDesignComponents.BadgeTone.WARNING
            "INVALID", "PROCESSING_ERROR" -> TropicalDesignComponents.BadgeTone.ERROR
            "NEEDS_REVIEW" -> TropicalDesignComponents.BadgeTone.GOLD
            else -> TropicalDesignComponents.BadgeTone.NEUTRAL
        }

        val badgeRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(activity, 10f) }
        }
        badgeRow.addView(
            TropicalDesignComponents.statusIndicator(
                activity,
                if (res.isDemo) "DEMO" else "PRODUCTION",
                if (res.isDemo) TropicalDesignComponents.BadgeTone.GOLD else TropicalDesignComponents.BadgeTone.SUCCESS
            ).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { rightMargin = dp(activity, 8f) }
            }
        )
        badgeRow.addView(TropicalDesignComponents.statusIndicator(activity, res.status, statusTone))
        card.addView(badgeRow)

        val scoreText = if (res.status == "PROCESSING_ERROR") "Pending / Error" else "${res.score} / ${res.maxScore}"
        card.addView(
            TropicalDesignComponents.summaryMetricTile(
                context = activity,
                label = "Evaluation Score",
                value = scoreText,
                accentHex = if (res.status == "VALID") p.green else p.accentGold,
                subtitle = "Model: ${res.modelVersion ?: LocalAiFallbackPolicy.MODEL} · Checked ${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date())}"
            ).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(activity, 10f) }
            }
        )

        card.addView(TextView(activity).apply {
            text = res.reasoningSummary.ifBlank { "Evaluation completed." }
            textSize = EverydayTropicalTheme.Typography.BODY_SP
            typeface = EverydayTropicalTheme.sansBold(activity)
            setTextColor(Color.parseColor(p.textPrimary))
            setLineSpacing(dp(activity, 3f).toFloat(), 1f)
            setPadding(0, 0, 0, dp(activity, 6f))
        })

        val isDup = res.duplicateCheck?.optBoolean("duplicate_detected", false) == true
        val metaLines = listOf(
            "Recommended Action: ${res.recommendedAction.uppercase(Locale.US)} · Human review: ${if (res.requiresHumanReview) "Required" else "Not needed"}",
            "Points Impact: ${if (res.isDemo) "0 pts (Demo isolated)" else "+${res.realPointsAwarded} pts committed"}",
            "Duplicate Check: ${if (isDup) "Duplicate detected" else "Unique evidence"}"
        )
        metaLines.forEach { line ->
            card.addView(TextView(activity).apply {
                text = line
                textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
                typeface = EverydayTropicalTheme.sansRegular(activity)
                setTextColor(Color.parseColor(p.textSecondary))
                setPadding(0, dp(activity, 3f), 0, dp(activity, 3f))
            })
        }

        if (res.criteriaResults.isNotEmpty() || res.observations.isNotEmpty() || res.contradictions.isNotEmpty()) {
            val detailBox = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(activity, 4f), 0, dp(activity, 4f))
            }
            if (res.criteriaResults.isNotEmpty()) {
                detailBox.addView(TextView(activity).apply {
                    text = "Criteria Breakdown"
                    textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
                    typeface = EverydayTropicalTheme.sansBold(activity)
                    setTextColor(Color.parseColor(p.accentGold))
                    setPadding(0, dp(activity, 4f), 0, dp(activity, 4f))
                })
                res.criteriaResults.forEach { crit ->
                    val name = crit.optString("criterion", "criterion")
                    val passed = crit.optBoolean("passed", false)
                    val detail = crit.optString("details", "")
                    detailBox.addView(TextView(activity).apply {
                        text = "${if (passed) "✓" else "✕"} $name: $detail"
                        textSize = EverydayTropicalTheme.Typography.METADATA_SP
                        typeface = EverydayTropicalTheme.sansRegular(activity)
                        setTextColor(Color.parseColor(if (passed) p.green else p.amber))
                        setPadding(0, dp(activity, 2f), 0, dp(activity, 2f))
                    })
                }
            }
            if (res.observations.isNotEmpty()) {
                detailBox.addView(TextView(activity).apply {
                    text = "Visual Observations"
                    textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
                    typeface = EverydayTropicalTheme.sansBold(activity)
                    setTextColor(Color.parseColor(p.accentGold))
                    setPadding(0, dp(activity, 8f), 0, dp(activity, 4f))
                })
                res.observations.forEach { obs ->
                    detailBox.addView(TextView(activity).apply {
                        text = "• $obs"
                        textSize = EverydayTropicalTheme.Typography.METADATA_SP
                        typeface = EverydayTropicalTheme.sansRegular(activity)
                        setTextColor(Color.parseColor(p.textPrimary))
                        setPadding(0, dp(activity, 2f), 0, dp(activity, 2f))
                    })
                }
            }
            if (res.contradictions.isNotEmpty()) {
                detailBox.addView(TextView(activity).apply {
                    text = "Contradictions"
                    textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
                    typeface = EverydayTropicalTheme.sansBold(activity)
                    setTextColor(Color.parseColor(p.error))
                    setPadding(0, dp(activity, 8f), 0, dp(activity, 4f))
                })
                res.contradictions.forEach { c ->
                    detailBox.addView(TextView(activity).apply {
                        text = "• $c"
                        textSize = EverydayTropicalTheme.Typography.METADATA_SP
                        typeface = EverydayTropicalTheme.sansRegular(activity)
                        setTextColor(Color.parseColor(p.error))
                        setPadding(0, dp(activity, 2f), 0, dp(activity, 2f))
                    })
                }
            }
            card.addView(
                TropicalDesignComponents.expandableDetails(
                    activity,
                    "Criteria & visual observations",
                    detailBox,
                    initiallyExpanded = true
                ).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(activity, 10f) }
                }
            )
        }

        container.addView(card)
    }
}
