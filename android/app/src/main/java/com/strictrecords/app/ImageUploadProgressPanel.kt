@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.LruCache
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import java.io.File
import kotlin.math.max

/**
 * Dedicated rectangular Upload & Analysis Progress Panel.
 *
 * Strictly separates:
 * 1. Real byte-accurate overall & per-image upload progress (`ProgressBar` + KB/MB telemetry)
 * 2. Per-image rows with OOM-safe sampled thumbnails, explicit `ImageTransferState`, and per-image Retry
 * 3. Separate 7-stage server analysis & points ledger progress indicator.
 *
 * Uses `EverydayTropicalTheme.palette(context)` semantic tokens for full Light & Dark theme support.
 */
class ImageUploadProgressPanel(
    context: Context,
    private val onRetryImage: (submissionId: String) -> Unit = { subId ->
        PersistentUploadQueueManager.retrySingleImage(context, subId)
    },
    private val onRetryBatch: (batchId: String) -> Unit = { batchId ->
        PersistentUploadQueueManager.retryFailedImagesInBatch(context, batchId)
    }
) : LinearLayout(context) {

    companion object {
        private val thumbnailCache = object : LruCache<String, Bitmap>(24) {}

        /**
         * Computes a power-of-2 `inSampleSize` so large camera photos never cause OOM.
         */
        @JvmStatic
        fun calculateInSampleSize(
            rawWidth: Int,
            rawHeight: Int,
            reqWidth: Int,
            reqHeight: Int
        ): Int {
            var inSampleSize = 1
            if (rawHeight > reqHeight || rawWidth > reqWidth) {
                val halfHeight = rawHeight / 2
                val halfWidth = rawWidth / 2
                while ((halfHeight / inSampleSize) >= reqHeight && (halfWidth / inSampleSize) >= reqWidth) {
                    inSampleSize *= 2
                }
            }
            return inSampleSize.coerceAtLeast(1)
        }

        /**
         * Safely decodes a thumbnail from disk using two-pass `inJustDecodeBounds` + `inSampleSize`.
         */
        @JvmStatic
        fun decodeSampledThumbnail(
            filePath: String,
            reqWidthPx: Int = 96,
            reqHeightPx: Int = 96
        ): Bitmap? {
            if (filePath.isBlank()) return null
            val file = File(filePath)
            if (!file.exists() || file.length() <= 0L) return null
            val cacheKey = "${file.absolutePath}:${file.length()}:${reqWidthPx}x$reqHeightPx"
            thumbnailCache.get(cacheKey)?.let { cached ->
                if (!cached.isRecycled) return cached
            }
            return runCatching {
                val boundsOpts = BitmapFactory.Options().apply {
                    inJustDecodeBounds = true
                }
                BitmapFactory.decodeFile(file.absolutePath, boundsOpts)
                if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) return@runCatching null

                val decodeOpts = BitmapFactory.Options().apply {
                    inSampleSize = calculateInSampleSize(
                        rawWidth = boundsOpts.outWidth,
                        rawHeight = boundsOpts.outHeight,
                        reqWidth = reqWidthPx.coerceAtLeast(32),
                        reqHeight = reqHeightPx.coerceAtLeast(32)
                    )
                    inPreferredConfig = Bitmap.Config.RGB_565
                }
                BitmapFactory.decodeFile(file.absolutePath, decodeOpts)?.also { bmp ->
                    thumbnailCache.put(cacheKey, bmp)
                }
            }.getOrNull()
        }
    }

    private val overallCard: LinearLayout
    private val tvOverallTitle = TextView(context)
    private val tvOverallStatusBadge: TextView
    private val tvOverallCounts = TextView(context)
    private val tvOverallBytes = TextView(context)
    private val overallProgressBar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal)
    private val tvNetworkNotice = TextView(context)
    private val btnRetryBatch: TextView

    private val imagesCard: LinearLayout
    private val imagesListContainer = LinearLayout(context)

    private val analysisCard: LinearLayout
    private val tvAnalysisStageSubtitle = TextView(context)
    private val analysisStagesContainer = LinearLayout(context)

    private var currentSnapshot: BatchUploadProgressSnapshot? = null

    init {
        orientation = VERTICAL
        tag = "sr_image_upload_progress_panel"
        layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

        val p = EverydayTropicalTheme.palette(context)

        // 1. Overall Progress Rectangular Card
        overallCard = LinearLayout(context).apply {
            orientation = VERTICAL
            background = rectangularCardDrawable(p.surfaceSolid, p.border, cornerDp = 10f)
            setPadding(dp(14), dp(14), dp(14), dp(14))
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(12)
            }
        }

        val overallHeaderRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        tvOverallTitle.apply {
            text = "Upload Progress"
            textSize = EverydayTropicalTheme.Typography.CARD_TITLE_SP
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(p.textPrimary))
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(8)
            }
        }
        overallHeaderRow.addView(tvOverallTitle)

        tvOverallStatusBadge = TropicalDesignComponents.statusIndicator(
            context = context,
            label = "UPLOADING",
            tone = TropicalDesignComponents.BadgeTone.NEUTRAL
        )
        overallHeaderRow.addView(tvOverallStatusBadge)
        overallCard.addView(overallHeaderRow)

        tvOverallCounts.apply {
            text = "Total: 0 · Uploaded: 0 · Remaining: 0"
            textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(p.textSecondary))
            setPadding(0, dp(6), 0, dp(6))
        }
        overallCard.addView(tvOverallCounts)

        overallProgressBar.apply {
            tag = "sr_overall_upload_progress_bar"
            isIndeterminate = false
            max = 100
            progress = 0
            progressTintList = ColorStateList.valueOf(Color.parseColor(p.green))
            progressBackgroundTintList = ColorStateList.valueOf(Color.parseColor(p.border))
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(8))
        }
        overallCard.addView(overallProgressBar)

        tvOverallBytes.apply {
            tag = "sr_overall_upload_bytes_label"
            text = "0 KB / 0 KB · 0%"
            textSize = EverydayTropicalTheme.Typography.METADATA_SP
            typeface = EverydayTropicalTheme.monoRegular(context)
            setTextColor(Color.parseColor(p.green))
            setPadding(0, dp(6), 0, 0)
        }
        overallCard.addView(tvOverallBytes)

        tvNetworkNotice.apply {
            visibility = View.GONE
            textSize = EverydayTropicalTheme.Typography.METADATA_SP
            typeface = EverydayTropicalTheme.sansBold(context)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8)
            }
        }
        overallCard.addView(tvNetworkNotice)

        btnRetryBatch = TropicalDesignComponents.secondaryButton(
            context = context,
            label = "Retry Failed Images Only",
            accentGold = true
        ) {
            currentSnapshot?.let { snap -> onRetryBatch(snap.batchId) }
        }.apply {
            visibility = View.GONE
            tag = "sr_retry_failed_batch_btn"
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10)
            }
        }
        overallCard.addView(btnRetryBatch)
        addView(overallCard)

        // 2. Individual Image Rows Rectangular Card
        imagesCard = LinearLayout(context).apply {
            orientation = VERTICAL
            background = rectangularCardDrawable(p.surfaceSolid, p.border, cornerDp = 10f)
            setPadding(dp(14), dp(14), dp(14), dp(14))
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(12)
            }
        }
        imagesCard.addView(TextView(context).apply {
            text = "Images in Batch"
            textSize = EverydayTropicalTheme.Typography.CARD_TITLE_SP
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(p.textPrimary))
            setPadding(0, 0, 0, dp(8))
        })
        imagesListContainer.orientation = VERTICAL
        imagesCard.addView(imagesListContainer)
        addView(imagesCard)

        // 3. Separate 7-Stage Analysis Progress Indicator Rectangular Card
        analysisCard = LinearLayout(context).apply {
            orientation = VERTICAL
            tag = "sr_analysis_stage_card"
            background = rectangularCardDrawable(p.surfaceSolid, p.border, cornerDp = 10f)
            setPadding(dp(14), dp(14), dp(14), dp(14))
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        analysisCard.addView(TextView(context).apply {
            text = "Analysis & Ledger Pipeline"
            textSize = EverydayTropicalTheme.Typography.CARD_TITLE_SP
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(p.textPrimary))
        })
        tvAnalysisStageSubtitle.apply {
            text = "Stage 1 of 7 · Uploading images"
            textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(p.textSecondary))
            setPadding(0, dp(4), 0, dp(10))
        }
        analysisCard.addView(tvAnalysisStageSubtitle)
        analysisStagesContainer.orientation = VERTICAL
        analysisCard.addView(analysisStagesContainer)
        addView(analysisCard)
    }

    fun render(snapshot: BatchUploadProgressSnapshot) {
        currentSnapshot = snapshot
        val p = EverydayTropicalTheme.palette(context)

        // 1. Overall Byte Progress Section
        tvOverallCounts.text = "Total: ${snapshot.totalImages} · Uploaded: ${snapshot.uploadedImages} · Remaining: ${snapshot.remainingImages}"
        overallProgressBar.progress = snapshot.overallUploadPercent
        tvOverallBytes.text = snapshot.formattedBytesSummary

        val (badgeText, badgeFg, badgeBg) = when {
            snapshot.queuedOfflineImages > 0 -> Triple("QUEUED_OFFLINE", p.amber, p.amberSoft)
            snapshot.stalledImages > 0 -> Triple("STALLED_RETRYING", p.amber, p.amberSoft)
            snapshot.failedImages > 0 -> Triple("FAILED (${snapshot.failedImages})", p.error, p.errorSoft)
            snapshot.remainingImages > 0 -> Triple("UPLOADING", p.teal, p.tealSoft)
            snapshot.analysisStage == AnalysisStage.COMPLETED -> Triple("COMPLETED", p.green, p.greenSoft)
            else -> Triple("UPLOADED", p.green, p.greenSoft)
        }
        styleBadge(tvOverallStatusBadge, badgeText, badgeFg, badgeBg)

        if (snapshot.primaryFailureKind == UploadFailureKind.MISSING_LOCAL_FILE ||
            snapshot.primaryFailureKind == UploadFailureKind.AUTH_ERROR
        ) {
            tvNetworkNotice.visibility = View.VISIBLE
            tvNetworkNotice.text = snapshot.shortErrorDescription
            tvNetworkNotice.setTextColor(Color.parseColor(p.error))
            tvNetworkNotice.background = rectangularCardDrawable(p.errorSoft, p.error, cornerDp = 8f)
        } else if (snapshot.queuedOfflineImages > 0) {
            tvNetworkNotice.visibility = View.VISIBLE
            tvNetworkNotice.text = snapshot.shortErrorDescription.ifBlank { ImageUploadTelemetry.MSG_SERVER_UNREACHABLE }
            tvNetworkNotice.setTextColor(Color.parseColor(p.amber))
            tvNetworkNotice.background = rectangularCardDrawable(p.amberSoft, p.amber, cornerDp = 8f)
        } else if (snapshot.stalledImages > 0) {
            tvNetworkNotice.visibility = View.VISIBLE
            tvNetworkNotice.text = "Transfer stalled on ${snapshot.stalledImages} image(s) — retrying from last confirmed byte offset."
            tvNetworkNotice.setTextColor(Color.parseColor(p.amber))
            tvNetworkNotice.background = rectangularCardDrawable(p.amberSoft, p.amber, cornerDp = 8f)
        } else {
            tvNetworkNotice.visibility = View.GONE
        }

        val retryableCount = snapshot.items.count { it.canRetryIndividually }
        btnRetryBatch.visibility = if (retryableCount > 0 && snapshot.uploadedImages > 0) View.VISIBLE else View.GONE

        // 2. Individual Image Rows
        imagesListContainer.removeAllViews()
        for (item in snapshot.items) {
            imagesListContainer.addView(buildImageRow(item))
        }

        // 3. Separate 7-Stage Analysis Indicator
        val activeStage = snapshot.analysisStage
        tvAnalysisStageSubtitle.text = "Stage ${activeStage.stepNumber} of ${AnalysisStage.ORDERED_STAGES.size} · ${snapshot.analysisStageDetail.ifBlank { activeStage.title }}"
        renderAnalysisStages(snapshot)
    }

    private fun buildImageRow(item: ImageUploadItemProgress): View {
        val p = EverydayTropicalTheme.palette(context)
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            tag = "sr_upload_item_${item.submissionId}"
            background = rectangularCardDrawable(p.surfaceAlt, p.border, cornerDp = 8f)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8)
            }
        }

        val thumb = ImageView(context).apply {
            layoutParams = LayoutParams(dp(48), dp(48)).apply {
                rightMargin = dp(10)
            }
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = rectangularCardDrawable(p.surfaceLow, p.border, cornerDp = 6f)
            contentDescription = item.displayName
        }
        val bmp = decodeSampledThumbnail(item.localFilePath, dp(48), dp(48))
        if (bmp != null) {
            thumb.setImageBitmap(bmp)
        }
        row.addView(thumb)

        val infoCol = LinearLayout(context).apply {
            orientation = VERTICAL
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(8)
            }
        }

        val topMetaRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topMetaRow.addView(TextView(context).apply {
            text = item.displayName.ifBlank { item.evidenceId }
            textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(p.textPrimary))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MIDDLE
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(6)
            }
        })

        val (stateFg, stateBg) = when (item.transferState) {
            ImageTransferState.UPLOADED -> p.green to p.greenSoft
            ImageTransferState.UPLOADING -> p.teal to p.tealSoft
            ImageTransferState.STALLED_RETRYING,
            ImageTransferState.QUEUED_OFFLINE -> p.amber to p.amberSoft
            ImageTransferState.FAILED -> p.error to p.errorSoft
            ImageTransferState.WAITING -> p.textSecondary to p.elevated
        }
        val stateBadge = TropicalDesignComponents.statusIndicator(
            context = context,
            label = item.transferState.name,
            tone = TropicalDesignComponents.BadgeTone.NEUTRAL
        ).also {
            styleBadge(it, item.transferState.name, stateFg, stateBg)
        }
        topMetaRow.addView(stateBadge)
        infoCol.addView(topMetaRow)

        infoCol.addView(TextView(context).apply {
            tag = "sr_upload_item_line_${item.submissionId}"
            text = item.formattedProgressLine
            textSize = EverydayTropicalTheme.Typography.METADATA_SP
            typeface = EverydayTropicalTheme.monoRegular(context)
            setTextColor(Color.parseColor(p.textSecondary))
            setPadding(0, dp(4), 0, dp(4))
        })

        infoCol.addView(TextView(context).apply {
            text = "ID: ${item.evidenceId}"
            textSize = 11f
            typeface = EverydayTropicalTheme.monoRegular(context)
            setTextColor(Color.parseColor(p.textDim))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, 0, 0, dp(4))
        })

        infoCol.addView(ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = false
            max = 100
            progress = item.uploadPercent
            progressTintList = ColorStateList.valueOf(Color.parseColor(stateFg))
            progressBackgroundTintList = ColorStateList.valueOf(Color.parseColor(p.border))
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(5))
        })

        val displayError = ImageUploadTelemetry.formatUserFacingError(item.lastError)
        if (displayError.isNotBlank() && item.transferState != ImageTransferState.UPLOADED) {
            infoCol.addView(TextView(context).apply {
                text = displayError
                textSize = 11.5f
                typeface = EverydayTropicalTheme.sansRegular(context)
                setTextColor(Color.parseColor(if (item.transferState == ImageTransferState.FAILED) p.error else p.amber))
                setPadding(0, dp(4), 0, 0)
            })
        }

        row.addView(infoCol)

        if (item.canRetryIndividually) {
            val retryBtn = TextView(context).apply {
                tag = "sr_retry_image_btn_${item.submissionId}"
                text = "Retry"
                textSize = EverydayTropicalTheme.Typography.METADATA_SP
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(p.onAccent))
                gravity = Gravity.CENTER
                minHeight = dp(40)
                setPadding(dp(12), dp(8), dp(12), dp(8))
                background = rectangularCardDrawable(p.accentGold, p.borderFocus, cornerDp = 8f)
                isClickable = true
                isFocusable = true
                contentDescription = "Retry ${item.displayName}"
                setOnClickListener { onRetryImage(item.submissionId) }
            }
            row.addView(retryBtn)
        }

        return row
    }

    private fun renderAnalysisStages(snapshot: BatchUploadProgressSnapshot) {
        val p = EverydayTropicalTheme.palette(context)
        analysisStagesContainer.removeAllViews()
        val currentStep = snapshot.analysisStage.stepNumber
        val allDone = snapshot.isTerminal && snapshot.analysisStage == AnalysisStage.COMPLETED

        for (stage in AnalysisStage.ORDERED_STAGES) {
            val isCompleted = allDone || stage.stepNumber < currentStep
            val isCurrent = !allDone && stage.stepNumber == currentStep

            val (icon, fg, bg) = when {
                isCompleted -> Triple("✓", p.green, p.greenSoft)
                isCurrent -> Triple("●", p.teal, p.tealSoft)
                else -> Triple("○", p.textDim, p.surfaceAlt)
            }

            val stageRow = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                tag = "sr_analysis_stage_${stage.name}"
                setPadding(0, dp(5), 0, dp(5))
            }

            stageRow.addView(TextView(context).apply {
                text = icon
                textSize = EverydayTropicalTheme.Typography.METADATA_SP
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(fg))
                gravity = Gravity.CENTER
                background = rectangularCardDrawable(bg, fg, cornerDp = 6f)
                layoutParams = LayoutParams(dp(24), dp(24)).apply {
                    rightMargin = dp(10)
                }
            })

            stageRow.addView(TextView(context).apply {
                text = "${stage.stepNumber}. ${stage.title}"
                textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
                typeface = if (isCurrent) EverydayTropicalTheme.sansBold(context) else EverydayTropicalTheme.sansRegular(context)
                setTextColor(Color.parseColor(if (isCompleted || isCurrent) p.textPrimary else p.textSecondary))
                layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })

            if (isCurrent) {
                stageRow.addView(TropicalDesignComponents.statusIndicator(
                    context = context,
                    label = "Active",
                    tone = TropicalDesignComponents.BadgeTone.GOLD
                ))
            } else if (isCompleted) {
                stageRow.addView(TextView(context).apply {
                    text = "Done"
                    textSize = 11.5f
                    typeface = EverydayTropicalTheme.sansBold(context)
                    setTextColor(Color.parseColor(p.green))
                })
            }

            analysisStagesContainer.addView(stageRow)
        }
    }

    private fun styleBadge(tv: TextView, label: String, fgHex: String, bgHex: String) {
        tv.text = label
        tv.setTextColor(Color.parseColor(fgHex))
        tv.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(6).toFloat()
            setColor(Color.parseColor(bgHex))
            setStroke(max(1, dp(1)), Color.parseColor(fgHex))
        }
    }

    private fun rectangularCardDrawable(
        fillHex: String,
        strokeHex: String,
        cornerDp: Float = 10f
    ): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            cornerDp,
            context.resources.displayMetrics
        )
        setColor(Color.parseColor(fillHex))
        setStroke(max(1, dp(1)), Color.parseColor(strokeHex))
    }

    private fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).toInt()
}
