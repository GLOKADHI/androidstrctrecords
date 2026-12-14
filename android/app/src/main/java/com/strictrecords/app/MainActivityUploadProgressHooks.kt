@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import kotlin.math.max

/**
 * Navigation-persistent Upload & Analysis Progress hooks for `MainActivity`.
 *
 * Keeps active upload byte progress and 7-stage analysis state visible across tab switches,
 * expands the full rectangular [ImageUploadProgressPanel] inside [EvidenceProcessingTrackerDialog],
 * and never discards or closes an active submission while processing.
 */
object MainActivityUploadProgressHooks {

    private val mainHandler = Handler(Looper.getMainLooper())
    private const val BANNER_TAG = "sr_persistent_upload_progress_banner"

    private fun dp(context: Context, value: Float): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value,
            context.resources.displayMetrics
        ).toInt()

    @JvmStatic
    fun hasActiveSubmission(context: Context): Boolean {
        val active = PersistentUploadQueueManager.getActiveBatchSnapshots(context)
        return active.any { it.hasActiveWork } || EvidenceProcessingManager.hasActiveSubmissions(context)
    }

    @JvmStatic
    fun showBatchUploadTracker(context: Context, submissionId: String) {
        EvidenceProcessingTrackerDialog(context, submissionId).show()
    }

    /**
     * Attaches a compact rectangular progress banner into [hostContainer] (e.g. `mainVert` above
     * `contentScroll`, or at index 0 of `contentContainer`) so active uploads remain visible
     * when navigating between tabs/screens.
     */
    @JvmStatic
    fun attachPersistentUploadProgressBanner(
        context: Context,
        hostContainer: ViewGroup,
        insertIndex: Int = 1
    ): LinearLayout {
        hostContainer.findViewWithTag<LinearLayout>(BANNER_TAG)?.let { existing ->
            refreshBanner(existing, context)
            return existing
        }

        val banner = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            tag = BANNER_TAG
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                val hPad = dp(context, 12f)
                val vPad = dp(context, 6f)
                setMargins(hPad, vPad, hPad, vPad)
            }
        }

        val queueListener: (PersistentUploadQueueManager.QueuedUploadRecord) -> Unit = {
            mainHandler.post { refreshBanner(banner, context) }
        }
        val evListener: (EvidenceProcessingManager.EvidenceRecord) -> Unit = {
            mainHandler.post { refreshBanner(banner, context) }
        }
        val progressListener: (EvidenceProcessingManager.ProgressEvent) -> Unit = {
            mainHandler.post { refreshBanner(banner, context) }
        }

        banner.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                PersistentUploadQueueManager.addListener(queueListener)
                EvidenceProcessingManager.addListener(evListener)
                EvidenceProcessingManager.addProgressListener(progressListener)
                refreshBanner(banner, context)
            }

            override fun onViewDetachedFromWindow(v: View) {
                PersistentUploadQueueManager.removeListener(queueListener)
                EvidenceProcessingManager.removeListener(evListener)
                EvidenceProcessingManager.removeProgressListener(progressListener)
            }
        })

        val safeIdx = insertIndex.coerceIn(0, hostContainer.childCount)
        hostContainer.addView(banner, safeIdx)
        refreshBanner(banner, context)
        return banner
    }

    @JvmStatic
    fun refreshBanner(banner: LinearLayout, context: Context) {
        val snapshots = PersistentUploadQueueManager.getActiveBatchSnapshots(context)
        val primary = snapshots.firstOrNull { it.hasActiveWork || it.failedImages > 0 || it.stalledImages > 0 || it.queuedOfflineImages > 0 }
        if (primary == null) {
            banner.visibility = View.GONE
            banner.removeAllViews()
            return
        }

        val p = EverydayTropicalTheme.palette(context)
        banner.visibility = View.VISIBLE
        banner.removeAllViews()

        val (strokeHex, fillHex) = when {
            primary.failedImages > 0 -> p.error to p.errorSoft
            primary.queuedOfflineImages > 0 || primary.stalledImages > 0 -> p.amber to p.amberSoft
            else -> p.green to p.surfaceSolid
        }

        banner.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(context, 10f).toFloat()
            setColor(Color.parseColor(fillHex))
            setStroke(max(1, dp(context, 1f)), Color.parseColor(strokeHex))
        }
        val pad = dp(context, 12f)
        banner.setPadding(pad, pad, pad, pad)
        banner.isClickable = true
        banner.isFocusable = true
        banner.setOnClickListener {
            showBatchUploadTracker(context, primary.primarySubmissionId)
        }

        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val titleText = when {
            primary.queuedOfflineImages > 0 ->
                "Queued Offline · ${primary.uploadedImages}/${primary.totalImages} images (${primary.formattedBytesSummary})"
            primary.stalledImages > 0 ->
                "Stalled · Retrying (${primary.formattedBytesSummary})"
            primary.failedImages > 0 ->
                "${primary.failedImages} image(s) failed · Tap Retry (${primary.formattedBytesSummary})"
            primary.remainingImages > 0 ->
                when {
                    primary.items.any { it.transferState == ImageTransferState.UPLOADING && it.uploadedBytes > 0L } ->
                        "Uploading ${primary.uploadedImages}/${primary.totalImages} · ${primary.formattedBytesSummary}"
                    primary.items.any { it.transferState == ImageTransferState.UPLOADING } ->
                        "Connecting to secure storage · ${primary.formattedBytesSummary}"
                    else ->
                        "Waiting to upload ${primary.remainingImages} image(s) · ${primary.formattedBytesSummary}"
                }
            else ->
                "Stage ${primary.analysisStage.stepNumber}/7: ${primary.analysisStage.title}"
        }

        topRow.addView(TextView(context).apply {
            tag = "sr_banner_title"
            text = titleText
            textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(p.textPrimary))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(context, 8f)
            }
        })

        if (primary.failedImages > 0 || primary.stalledImages > 0) {
            topRow.addView(TextView(context).apply {
                tag = "sr_banner_retry_btn"
                text = "Retry"
                textSize = EverydayTropicalTheme.Typography.METADATA_SP
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(p.onAccent))
                setPadding(dp(context, 10f), dp(context, 5f), dp(context, 10f), dp(context, 5f))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(context, 6f).toFloat()
                    setColor(Color.parseColor(p.accentGold))
                }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { rightMargin = dp(context, 6f) }
                setOnClickListener {
                    PersistentUploadQueueManager.retryFailedImagesInBatch(context, primary.batchId)
                    refreshBanner(banner, context)
                }
            })
        }

        topRow.addView(TextView(context).apply {
            tag = "sr_banner_details_btn"
            text = "Details"
            textSize = EverydayTropicalTheme.Typography.METADATA_SP
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(strokeHex))
            setPadding(dp(context, 8f), dp(context, 5f), dp(context, 8f), dp(context, 5f))
            setOnClickListener {
                showBatchUploadTracker(context, primary.primarySubmissionId)
            }
        })
        banner.addView(topRow)

        banner.addView(ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = false
            max = 100
            progress = primary.overallUploadPercent
            progressTintList = ColorStateList.valueOf(Color.parseColor(strokeHex))
            progressBackgroundTintList = ColorStateList.valueOf(Color.parseColor(p.border))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(context, 5f)
            ).apply {
                topMargin = dp(context, 6f)
                bottomMargin = dp(context, 4f)
            }
        })

        banner.addView(TextView(context).apply {
            tag = "sr_banner_stage_label"
            text = "Analysis Stage ${primary.analysisStage.stepNumber}/7: ${primary.analysisStage.title}"
            textSize = EverydayTropicalTheme.Typography.METADATA_SP
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(p.textSecondary))
        })
    }
}
