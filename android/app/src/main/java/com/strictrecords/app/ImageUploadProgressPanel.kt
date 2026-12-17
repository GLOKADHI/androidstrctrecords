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
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.max

/**
 * Dedicated rectangular Upload & 7-Stage Pipeline Progress Panel (R3, R6).
 *
 * Strictly separates:
 * 1. Transport progress: determinate `UploadTask` byte transfer for Cloud Storage / Local Proxy
 *    vs indeterminate operation states (`Writing evidence`, `Waiting for commit`,
 *    `Commit acknowledged`) without fake percentages for Firestore atomic writes.
 * 2. Per-image rows with OOM-safe sampled thumbnails, `syncFidelity` badges
 *    (`ORIGINAL_EVIDENCE_SYNCED` vs `INLINE_PREVIEW_SYNCED`), and per-image Retry.
 * 3. Canonical 7-stage `PipelineStage` progress (`"Preparing Evidence"` ..
 *    `"Saving Results and Synchronizing"`) with per-stage status, timestamps, retry info,
 *    and sanitized error details.
 * 4. Expandable [UploadDiagnosticsPanelView].
 */
class ImageUploadProgressPanel(
    context: Context,
    private val onRetryImage: (submissionId: String) -> Unit = { subId ->
        EvidencePipelineRepository.manualRetry(context, subId)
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

        private fun formatShortTimeIst(epochMs: Long): String {
            if (epochMs <= 0L) return ""
            val fmt = SimpleDateFormat("hh:mm:ss a", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("Asia/Kolkata")
            }
            return fmt.format(Date(epochMs))
        }

        private fun formatExactBytesLabel(bytes: Long): String {
            val safe = bytes.coerceAtLeast(0L)
            return "${NumberFormat.getIntegerInstance(Locale.US).format(safe)} B"
        }
    }

    private val overallCard: LinearLayout
    private val tvOverallTitle = TextView(context)
    private val tvOverallStatusBadge: TextView
    private val tvSyncFidelityBadge: TextView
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

    val diagnosticsPanel = UploadDiagnosticsPanelView(context, initiallyExpanded = false)

    private var currentSnapshot: BatchUploadProgressSnapshot? = null

    init {
        orientation = VERTICAL
        tag = "sr_image_upload_progress_panel"
        layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

        val p = EverydayTropicalTheme.palette(context)

        // 1. Overall Transport Progress Rectangular Card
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
            text = "Upload & Transport Progress"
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

        tvSyncFidelityBadge = TextView(context).apply {
            tag = "sr_sync_fidelity_badge"
            visibility = View.GONE
            textSize = 11f
            typeface = EverydayTropicalTheme.sansBold(context)
            setPadding(dp(8), dp(4), dp(8), dp(4))
            layoutParams = LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6)
            }
        }
        overallCard.addView(tvSyncFidelityBadge)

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
            text = "Evidence Files in Submission"
            textSize = EverydayTropicalTheme.Typography.CARD_TITLE_SP
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(p.textPrimary))
            setPadding(0, 0, 0, dp(8))
        })
        imagesListContainer.orientation = VERTICAL
        imagesCard.addView(imagesListContainer)
        addView(imagesCard)

        // 3. Separate 7-Stage Pipeline Progress Indicator Rectangular Card
        analysisCard = LinearLayout(context).apply {
            orientation = VERTICAL
            tag = "sr_analysis_stage_card"
            background = rectangularCardDrawable(p.surfaceSolid, p.border, cornerDp = 10f)
            setPadding(dp(14), dp(14), dp(14), dp(14))
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(12)
            }
        }
        analysisCard.addView(TextView(context).apply {
            text = "7-Stage Evidence Pipeline"
            textSize = EverydayTropicalTheme.Typography.CARD_TITLE_SP
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(p.textPrimary))
        })
        tvAnalysisStageSubtitle.apply {
            tag = "sr_pipeline_stage_subtitle"
            text = "Stage 1 of 7 · Preparing Evidence"
            textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(p.textSecondary))
            setPadding(0, dp(4), 0, dp(10))
        }
        analysisCard.addView(tvAnalysisStageSubtitle)
        analysisStagesContainer.orientation = VERTICAL
        analysisCard.addView(analysisStagesContainer)
        addView(analysisCard)

        // 4. Expandable Technical Diagnostics Panel
        diagnosticsPanel.layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        addView(diagnosticsPanel)
    }

    fun render(snapshot: BatchUploadProgressSnapshot) {
        render(snapshot, emptyList())
    }

    fun render(
        snapshot: BatchUploadProgressSnapshot,
        pipelineRecords: List<EvidencePipelineRecord>
    ) {
        currentSnapshot = snapshot
        val p = EverydayTropicalTheme.palette(context)

        val bySubId = if (pipelineRecords.isNotEmpty()) {
            pipelineRecords.associateBy { it.submissionId }
        } else {
            snapshot.items.mapNotNull { item ->
                EvidencePipelineRepository.getRecord(context, item.submissionId)?.let { item.submissionId to it }
            }.toMap()
        }
        val primaryRecord = snapshot.items.firstOrNull()?.let { bySubId[it.submissionId] }
            ?: bySubId.values.firstOrNull()
        val primaryItem = snapshot.items.firstOrNull()
        val effectiveProvider = primaryRecord?.transport?.provider ?: primaryItem?.uploadProvider ?: UploadProvider.NONE
        val effectiveFidelity = primaryRecord?.transport?.syncFidelity?.ifBlank { primaryItem?.syncFidelity.orEmpty() }
            ?: primaryItem?.syncFidelity.orEmpty()
        val isPreviewOnly = effectiveFidelity == FirestoreInlineEvidenceCodec.SYNC_FIDELITY_PREVIEW
        val isFirestoreInline = effectiveProvider == UploadProvider.FIRESTORE_INLINE
        val effectiveOpState = primaryRecord?.transport?.firestoreOpState
            ?: primaryItem?.firestoreOpState
            ?: FirestoreWriteOpState.IDLE

        // 1. Overall Transport Progress Section (strictly separated from workflow stages)
        val committedLabel = if (isPreviewOnly) "Preview Synced" else "Uploaded"
        tvOverallCounts.text = if (isFirestoreInline) {
            "Total: ${snapshot.totalImages} · $committedLabel: ${snapshot.uploadedImages} · Remaining: ${snapshot.remainingImages} · Provider: Firestore Inline"
        } else {
            "Total: ${snapshot.totalImages} · $committedLabel: ${snapshot.uploadedImages} · Remaining: ${snapshot.remainingImages}"
        }

        if (isFirestoreInline) {
            val isActivelyWriting = effectiveOpState == FirestoreWriteOpState.WRITING_EVIDENCE ||
                effectiveOpState == FirestoreWriteOpState.WAITING_FOR_COMMIT
            val isCommitted = effectiveOpState == FirestoreWriteOpState.COMMIT_ACKNOWLEDGED ||
                (primaryRecord?.isReceiptConfirmed == true)
            overallProgressBar.isIndeterminate = isActivelyWriting && snapshot.failedImages == 0 && snapshot.queuedOfflineImages == 0
            overallProgressBar.progress = when {
                snapshot.failedImages > 0 || snapshot.queuedOfflineImages > 0 -> 0
                isActivelyWriting -> 0
                isCommitted -> 100
                else -> 0
            }
            val bytesStr = formatExactBytesLabel(primaryRecord?.originalByteSize ?: snapshot.totalBytes)
            tvOverallBytes.text = when {
                snapshot.failedImages > 0 -> "Firestore write failed ($bytesStr preserved locally)"
                snapshot.queuedOfflineImages > 0 -> "Paused offline ($bytesStr preserved locally)"
                isPreviewOnly && isCommitted -> "Preview Synced (Original Retained Locally)"
                isCommitted -> "Committed ($bytesStr)"
                effectiveOpState != FirestoreWriteOpState.IDLE -> "${effectiveOpState.label} ($bytesStr)"
                else -> "Waiting to write ($bytesStr)"
            }
        } else {
            overallProgressBar.isIndeterminate = false
            overallProgressBar.progress = snapshot.overallUploadPercent
            tvOverallBytes.text = if (isPreviewOnly) {
                "Preview Synced (Original Retained Locally) · ${ImageUploadTelemetry.formatBytes(snapshot.totalBytes)}"
            } else {
                snapshot.formattedBytesSummary
            }
        }

        val (badgeText, badgeFg, badgeBg) = when {
            snapshot.queuedOfflineImages > 0 -> Triple("QUEUED_OFFLINE", p.amber, p.amberSoft)
            snapshot.stalledImages > 0 -> Triple("STALLED_RETRYING", p.amber, p.amberSoft)
            snapshot.failedImages > 0 -> Triple("FAILED (${snapshot.failedImages})", p.error, p.errorSoft)
            isPreviewOnly -> Triple("PREVIEW SYNCED", p.amber, p.amberSoft)
            isFirestoreInline && effectiveOpState in setOf(FirestoreWriteOpState.WRITING_EVIDENCE, FirestoreWriteOpState.WAITING_FOR_COMMIT) ->
                Triple("FIRESTORE WRITE", p.teal, p.tealSoft)
            snapshot.remainingImages > 0 -> Triple("UPLOADING", p.teal, p.tealSoft)
            primaryRecord?.isTerminal == true || snapshot.currentStageComplete() -> Triple("COMPLETED", p.green, p.greenSoft)
            isFirestoreInline -> Triple("COMMITTED", p.green, p.greenSoft)
            else -> Triple("UPLOADED", p.green, p.greenSoft)
        }
        styleBadge(tvOverallStatusBadge, badgeText, badgeFg, badgeBg)

        if (effectiveFidelity.isNotBlank()) {
            tvSyncFidelityBadge.visibility = View.VISIBLE
            if (isPreviewOnly) {
                styleBadge(
                    tvSyncFidelityBadge,
                    "Preview Synced (Original Retained Locally)",
                    p.amber,
                    p.amberSoft
                )
            } else {
                styleBadge(
                    tvSyncFidelityBadge,
                    "Original Evidence Synced (Exact SHA-256 Verified)",
                    p.green,
                    p.greenSoft
                )
            }
        } else {
            tvSyncFidelityBadge.visibility = View.GONE
        }

        val sanitizedShortErr = UploadDiagnosticsPanelView.sanitizeDiagnosticError(
            primaryRecord?.lastError?.takeIf { it.isNotBlank() } ?: snapshot.shortErrorDescription
        )
        if (snapshot.primaryFailureKind in setOf(
                UploadFailureKind.MISSING_LOCAL_FILE,
                UploadFailureKind.INVALID_EVIDENCE,
                UploadFailureKind.CHECKSUM_MISMATCH,
                UploadFailureKind.AUTH_ERROR,
                UploadFailureKind.FIRESTORE_PERMISSION_DENIED,
                UploadFailureKind.OVERSIZED_DOCUMENT
            )
        ) {
            tvNetworkNotice.visibility = View.VISIBLE
            tvNetworkNotice.text = sanitizedShortErr.ifBlank { snapshot.shortErrorDescription }
            tvNetworkNotice.setTextColor(Color.parseColor(p.error))
            tvNetworkNotice.background = rectangularCardDrawable(p.errorSoft, p.error, cornerDp = 8f)
        } else if (snapshot.queuedOfflineImages > 0) {
            tvNetworkNotice.visibility = View.VISIBLE
            tvNetworkNotice.text = sanitizedShortErr.ifBlank { ImageUploadTelemetry.MSG_SERVER_UNREACHABLE }
            tvNetworkNotice.setTextColor(Color.parseColor(p.amber))
            tvNetworkNotice.background = rectangularCardDrawable(p.amberSoft, p.amber, cornerDp = 8f)
        } else if (snapshot.stalledImages > 0) {
            tvNetworkNotice.visibility = View.VISIBLE
            tvNetworkNotice.text = "Transfer stalled on ${snapshot.stalledImages} image(s) — retrying from last confirmed state."
            tvNetworkNotice.setTextColor(Color.parseColor(p.amber))
            tvNetworkNotice.background = rectangularCardDrawable(p.amberSoft, p.amber, cornerDp = 8f)
        } else if (primaryRecord?.retryRequired == true || snapshot.failedImages > 0) {
            tvNetworkNotice.visibility = View.VISIBLE
            tvNetworkNotice.text = sanitizedShortErr.ifBlank { "Retry required — tap Retry to resume upload." }
            tvNetworkNotice.setTextColor(Color.parseColor(p.error))
            tvNetworkNotice.background = rectangularCardDrawable(p.errorSoft, p.error, cornerDp = 8f)
        } else {
            tvNetworkNotice.visibility = View.GONE
        }

        val retryableCount = snapshot.items.count { it.canRetryIndividually }
        btnRetryBatch.visibility = if (retryableCount > 0 && snapshot.uploadedImages > 0) View.VISIBLE else View.GONE

        // 2. Individual Image Rows
        imagesListContainer.removeAllViews()
        for (item in snapshot.items) {
            imagesListContainer.addView(buildImageRow(item, bySubId[item.submissionId]))
        }

        // 3. Separate 7-Stage Pipeline Indicator (R3)
        val activePipeStage = primaryRecord?.currentStage ?: snapshot.pipelineStage
        val aiSuffix = primaryRecord?.aiJob?.let { " · AI: ${it.processingState}" }.orEmpty()
        tvAnalysisStageSubtitle.text = "Stage ${activePipeStage.stepNumber} of 7 · ${activePipeStage.displayName}$aiSuffix"
        renderPipelineStages(snapshot, primaryRecord)

        // 4. Bind Expandable Technical Diagnostics Panel
        if (primaryRecord != null) {
            diagnosticsPanel.bind(primaryRecord)
        } else if (primaryItem != null) {
            diagnosticsPanel.bindFromBatchItem(primaryItem, snapshot)
        }
    }

    private fun BatchUploadProgressSnapshot.currentStageComplete(): Boolean =
        isTerminal && (pipelineStage == PipelineStage.SAVING_RESULTS_AND_SYNCING || analysisStage == AnalysisStage.COMPLETED)

    private fun buildImageRow(
        item: ImageUploadItemProgress,
        pipelineRecord: EvidencePipelineRecord?
    ): View {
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

        val provider = pipelineRecord?.transport?.provider ?: item.uploadProvider
        val opState = pipelineRecord?.transport?.firestoreOpState ?: item.firestoreOpState
        val fidelity = pipelineRecord?.transport?.syncFidelity?.ifBlank { item.syncFidelity } ?: item.syncFidelity
        val previewOnly = fidelity == FirestoreInlineEvidenceCodec.SYNC_FIDELITY_PREVIEW
        val isFirestoreInline = provider == UploadProvider.FIRESTORE_INLINE

        val (badgeLabel, stateFg, stateBg) = when {
            item.transferState == ImageTransferState.FAILED -> Triple("FAILED", p.error, p.errorSoft)
            item.transferState == ImageTransferState.QUEUED_OFFLINE -> Triple("QUEUED_OFFLINE", p.amber, p.amberSoft)
            item.transferState == ImageTransferState.STALLED_RETRYING -> Triple("STALLED_RETRYING", p.amber, p.amberSoft)
            previewOnly -> Triple("PREVIEW SYNCED", p.amber, p.amberSoft)
            isFirestoreInline && opState in setOf(FirestoreWriteOpState.WRITING_EVIDENCE, FirestoreWriteOpState.WAITING_FOR_COMMIT) ->
                Triple(opState.name, p.teal, p.tealSoft)
            isFirestoreInline && opState == FirestoreWriteOpState.COMMIT_ACKNOWLEDGED ->
                Triple("COMMITTED", p.green, p.greenSoft)
            item.transferState == ImageTransferState.UPLOADED -> Triple("UPLOADED", p.green, p.greenSoft)
            item.transferState == ImageTransferState.UPLOADING -> Triple("UPLOADING", p.teal, p.tealSoft)
            else -> Triple("WAITING", p.textSecondary, p.elevated)
        }
        val stateBadge = TropicalDesignComponents.statusIndicator(
            context = context,
            label = badgeLabel,
            tone = TropicalDesignComponents.BadgeTone.NEUTRAL
        ).also {
            styleBadge(it, badgeLabel, stateFg, stateBg)
        }
        topMetaRow.addView(stateBadge)
        infoCol.addView(topMetaRow)

        val lineText = when {
            previewOnly -> "${item.displayName.ifBlank { item.evidenceId }} — Preview Synced (Original Retained Locally)"
            isFirestoreInline && opState == FirestoreWriteOpState.COMMIT_ACKNOWLEDGED ->
                "${item.displayName.ifBlank { item.evidenceId }} — Committed (${formatExactBytesLabel(item.totalBytes)})"
            else -> item.formattedProgressLine
        }
        infoCol.addView(TextView(context).apply {
            tag = "sr_upload_item_line_${item.submissionId}"
            text = lineText
            textSize = EverydayTropicalTheme.Typography.METADATA_SP
            typeface = EverydayTropicalTheme.monoRegular(context)
            setTextColor(Color.parseColor(p.textSecondary))
            setPadding(0, dp(4), 0, dp(4))
        })

        infoCol.addView(TextView(context).apply {
            val ackSuffix = if (pipelineRecord?.isReceiptConfirmed == true || item.serverAcknowledgement.isNotBlank()) {
                " · Receipt Confirmed"
            } else {
                " · Receipt Pending"
            }
            text = "ID: ${item.evidenceId}$ackSuffix"
            textSize = 11f
            typeface = EverydayTropicalTheme.monoRegular(context)
            setTextColor(Color.parseColor(p.textDim))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, 0, 0, dp(4))
        })

        infoCol.addView(ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            tag = "sr_upload_item_bar_${item.submissionId}"
            max = 100
            if (isFirestoreInline) {
                val activeWrite = (opState == FirestoreWriteOpState.WRITING_EVIDENCE ||
                    opState == FirestoreWriteOpState.WAITING_FOR_COMMIT) &&
                    item.transferState != ImageTransferState.FAILED &&
                    item.transferState != ImageTransferState.QUEUED_OFFLINE
                isIndeterminate = activeWrite
                progress = if (opState == FirestoreWriteOpState.COMMIT_ACKNOWLEDGED &&
                    item.transferState != ImageTransferState.FAILED
                ) 100 else 0
            } else {
                isIndeterminate = false
                progress = item.uploadPercent
            }
            progressTintList = ColorStateList.valueOf(Color.parseColor(stateFg))
            progressBackgroundTintList = ColorStateList.valueOf(Color.parseColor(p.border))
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(5))
        })

        val displayError = UploadDiagnosticsPanelView.sanitizeDiagnosticError(
            ImageUploadTelemetry.formatUserFacingError(item.lastError)
        )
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

        val showRetry = item.canRetryIndividually || pipelineRecord?.retryRequired == true ||
            pipelineRecord?.stages?.any { it.status == StageStatus.FAILED || it.status == StageStatus.RETRY_REQUIRED } == true
        if (showRetry) {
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

    private fun renderPipelineStages(
        snapshot: BatchUploadProgressSnapshot,
        primaryRecord: EvidencePipelineRecord?
    ) {
        val p = EverydayTropicalTheme.palette(context)
        analysisStagesContainer.removeAllViews()

        val stageRecordsByStage = primaryRecord?.stages?.associateBy { it.stageId } ?: emptyMap()
        val activeStage = primaryRecord?.currentStage ?: snapshot.pipelineStage
        val allDone = primaryRecord?.isTerminal == true ||
            (snapshot.isTerminal && snapshot.analysisStage == AnalysisStage.COMPLETED)
        val hasPrimaryFailure = snapshot.failedImages > 0 || snapshot.queuedOfflineImages > 0 ||
            primaryRecord?.retryRequired == true

        for (stage in PipelineStage.ORDERED_STAGES) {
            val rec = stageRecordsByStage[stage]
            val resolvedStatus = rec?.status ?: when {
                allDone -> StageStatus.COMPLETED
                hasPrimaryFailure && stage.stepNumber == activeStage.stepNumber ->
                    if (primaryRecord?.retryRequired == true) StageStatus.RETRY_REQUIRED else StageStatus.FAILED
                stage.stepNumber < activeStage.stepNumber -> StageStatus.COMPLETED
                stage.stepNumber == activeStage.stepNumber -> StageStatus.IN_PROGRESS
                else -> StageStatus.PENDING
            }

            val (icon, fg, bg) = when (resolvedStatus) {
                StageStatus.COMPLETED -> Triple("✓", p.green, p.greenSoft)
                StageStatus.IN_PROGRESS -> Triple("●", p.teal, p.tealSoft)
                StageStatus.FAILED -> Triple("✕", p.error, p.errorSoft)
                StageStatus.RETRY_REQUIRED -> Triple("↻", p.amber, p.amberSoft)
                StageStatus.SKIPPED -> Triple("—", p.textDim, p.surfaceAlt)
                StageStatus.PENDING -> Triple("○", p.textDim, p.surfaceAlt)
            }

            val stageRow = LinearLayout(context).apply {
                orientation = VERTICAL
                tag = "sr_pipeline_stage_${stage.name}"
                setPadding(0, dp(5), 0, dp(5))
            }

            val topLine = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }

            topLine.addView(TextView(context).apply {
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

            topLine.addView(TextView(context).apply {
                text = "${stage.stepNumber}. ${stage.displayName}"
                textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
                typeface = if (resolvedStatus == StageStatus.IN_PROGRESS || resolvedStatus == StageStatus.FAILED || resolvedStatus == StageStatus.RETRY_REQUIRED) {
                    EverydayTropicalTheme.sansBold(context)
                } else {
                    EverydayTropicalTheme.sansRegular(context)
                }
                setTextColor(Color.parseColor(
                    if (resolvedStatus == StageStatus.PENDING || resolvedStatus == StageStatus.SKIPPED) p.textSecondary else p.textPrimary
                ))
                layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    rightMargin = dp(6)
                }
            })

            val statusBadgeLabel = when (resolvedStatus) {
                StageStatus.COMPLETED -> "Done"
                StageStatus.IN_PROGRESS -> "Active"
                StageStatus.FAILED -> "Failed"
                StageStatus.RETRY_REQUIRED -> "Retry"
                StageStatus.SKIPPED -> "Skipped"
                StageStatus.PENDING -> "Pending"
            }
            topLine.addView(TextView(context).apply {
                text = statusBadgeLabel
                textSize = 11f
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(fg))
            })
            stageRow.addView(topLine)

            val metaParts = mutableListOf<String>()
            if (rec != null) {
                if (rec.startedAtMs > 0L) metaParts.add("Start ${formatShortTimeIst(rec.startedAtMs)}")
                if (rec.completedAtMs > 0L) metaParts.add("End ${formatShortTimeIst(rec.completedAtMs)}")
                if (rec.retryCount > 0) metaParts.add("Retries: ${rec.retryCount}")
            }
            if (metaParts.isNotEmpty()) {
                stageRow.addView(TextView(context).apply {
                    text = metaParts.joinToString(" · ")
                    textSize = 10.5f
                    typeface = EverydayTropicalTheme.monoRegular(context)
                    setTextColor(Color.parseColor(p.textDim))
                    setPadding(dp(34), dp(2), 0, 0)
                })
            }

            val stageErr = UploadDiagnosticsPanelView.sanitizeDiagnosticError(rec?.error)
            if (stageErr.isNotBlank() && (resolvedStatus == StageStatus.FAILED || resolvedStatus == StageStatus.RETRY_REQUIRED || resolvedStatus == StageStatus.PENDING)) {
                stageRow.addView(TextView(context).apply {
                    text = stageErr
                    textSize = 11f
                    typeface = EverydayTropicalTheme.sansRegular(context)
                    setTextColor(Color.parseColor(if (resolvedStatus == StageStatus.FAILED) p.error else p.amber))
                    setPadding(dp(34), dp(2), 0, 0)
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
