@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import java.util.WeakHashMap
import kotlin.math.max

/**
 * Navigation-persistent, compact, collapsible Upload & Analysis Progress hooks for `MainActivity`.
 *
 * Keeps active upload byte progress and 7-stage analysis state visible across tab switches
 * without covering the header or primary navigation, expands the full rectangular
 * [ImageUploadProgressPanel] inside [EvidenceProcessingTrackerDialog], and never spins
 * indefinitely at 0% when paused or failed.
 */
object MainActivityUploadProgressHooks {

    private val mainHandler = Handler(Looper.getMainLooper())
    private const val BANNER_TAG = "sr_persistent_upload_progress_banner"
    private val collapsedStateByBanner = WeakHashMap<LinearLayout, Boolean>()

    private fun dp(context: Context, value: Float): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value,
            context.resources.displayMetrics
        ).toInt()

    @JvmStatic
    fun isBannerCollapsed(banner: LinearLayout): Boolean = collapsedStateByBanner[banner] == true

    @JvmStatic
    fun setBannerCollapsed(banner: LinearLayout, collapsed: Boolean, context: Context) {
        collapsedStateByBanner[banner] = collapsed
        refreshBanner(banner, context)
    }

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
     * Attaches a compact, collapsible rectangular progress banner into [hostContainer] (e.g.
     * `mainVert` below `header` and above `contentScroll` / `nav`) so active uploads remain
     * visible across screens without covering the header or primary navigation.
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
                val hPad = dp(context, 10f)
                val vPad = dp(context, 4f)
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
            collapsedStateByBanner.remove(banner)
            return
        }

        val p = EverydayTropicalTheme.palette(context)
        val collapsed = isBannerCollapsed(banner)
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
        val hPad = dp(context, 10f)
        val vPad = dp(context, if (collapsed) 6f else 8f)
        banner.setPadding(hPad, vPad, hPad, vPad)
        banner.isClickable = true
        banner.isFocusable = true
        banner.setOnClickListener {
            setBannerCollapsed(banner, !collapsed, context)
        }

        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val titleText = when {
            primary.failedImages > 0 ->
                "${primary.failedImages} image(s) failed · ${primary.formattedBytesSummary}"
            primary.queuedOfflineImages > 0 ->
                "Upload paused · ${primary.formattedBytesSummary}"
            primary.stalledImages > 0 ->
                "Stalled · ${primary.formattedBytesSummary}"
            primary.remainingImages > 0 ->
                when {
                    primary.items.any { it.transferState == ImageTransferState.UPLOADING && it.uploadedBytes > 0L } ->
                        "Uploading ${primary.uploadedImages}/${primary.totalImages} · ${primary.formattedBytesSummary}"
                    primary.items.any { it.transferState == ImageTransferState.UPLOADING } ->
                        "Connecting to secure storage · ${primary.formattedBytesSummary}"
                    else ->
                        "Queued ${primary.remainingImages} image(s) · ${primary.formattedBytesSummary}"
                }
            else ->
                "Stage ${primary.analysisStage.stepNumber}/7: ${primary.analysisStage.title}"
        }

        topRow.addView(TextView(context).apply {
            tag = "sr_banner_title"
            text = titleText
            textSize = EverydayTropicalTheme.Typography.METADATA_SP
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(p.textPrimary))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(context, 6f)
            }
        })

        if (primary.failedImages > 0 || primary.stalledImages > 0 || primary.queuedOfflineImages > 0) {
            topRow.addView(TextView(context).apply {
                tag = "sr_banner_retry_btn"
                text = "Retry"
                textSize = 11.5f
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(p.onAccent))
                setPadding(dp(context, 9f), dp(context, 4f), dp(context, 9f), dp(context, 4f))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(context, 6f).toFloat()
                    setColor(Color.parseColor(p.accentGold))
                }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { rightMargin = dp(context, 4f) }
                setOnClickListener {
                    PersistentUploadQueueManager.retryFailedImagesInBatch(context, primary.batchId)
                    refreshBanner(banner, context)
                }
            })
        }

        topRow.addView(TextView(context).apply {
            tag = "sr_banner_details_btn"
            text = "Details"
            textSize = 11.5f
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(strokeHex))
            setPadding(dp(context, 6f), dp(context, 4f), dp(context, 6f), dp(context, 4f))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = dp(context, 2f) }
            setOnClickListener {
                showBatchUploadTracker(context, primary.primarySubmissionId)
            }
        })

        topRow.addView(TextView(context).apply {
            tag = "sr_banner_collapse_btn"
            text = if (collapsed) "▾" else "▴"
            contentDescription = if (collapsed) "Expand upload banner" else "Collapse upload banner"
            textSize = 13f
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(p.textSecondary))
            gravity = Gravity.CENTER
            setPadding(dp(context, 6f), dp(context, 2f), dp(context, 4f), dp(context, 2f))
            setOnClickListener {
                setBannerCollapsed(banner, !collapsed, context)
            }
        })
        banner.addView(topRow)

        if (collapsed) {
            return
        }

        // Determinate progress bar only — never spins indefinitely at 0% when paused or failed.
        banner.addView(ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            tag = "sr_banner_progress_bar"
            isIndeterminate = false
            max = 100
            progress = primary.overallUploadPercent
            progressTintList = ColorStateList.valueOf(Color.parseColor(strokeHex))
            progressBackgroundTintList = ColorStateList.valueOf(Color.parseColor(p.border))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(context, 4f)
            ).apply {
                topMargin = dp(context, 5f)
                bottomMargin = dp(context, 4f)
            }
        })

        if (primary.shortErrorDescription.isNotBlank()) {
            banner.addView(TextView(context).apply {
                tag = "sr_banner_error_label"
                text = primary.shortErrorDescription
                textSize = 11.5f
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(if (primary.failedImages > 0) p.error else p.amber))
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, 0, 0, dp(context, 2f))
            })
        }

        val stageSuffix = when {
            primary.failedImages > 0 -> " · Failed"
            primary.queuedOfflineImages > 0 -> " · Paused"
            else -> ""
        }
        banner.addView(TextView(context).apply {
            tag = "sr_banner_stage_label"
            text = "Analysis Stage ${primary.analysisStage.stepNumber}/7: ${primary.analysisStage.title}$stageSuffix"
            textSize = 11f
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(p.textSecondary))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
    }
}
