@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max

/**
 * Navigation-persistent, compact, collapsible, and dismissible Upload & 7-Stage Progress Banner (R3, R6).
 *
 * Observes [EvidencePipelineRepository.recordsFlow] with lifecycle-safe attach/detach cleanup,
 * displays evidence name, overall stage (`Stage X/7 · <Title>`), real transport state
 * (determinate byte transfer vs indeterminate Firestore atomic write states), retry status,
 * sanitized last error, backend receipt status, Retry, Details, Diagnostics expand toggle, and Dismiss (`✕`).
 *
 * Dismissing stores `(submissionId, updatedAtMs)` and NEVER cancels upload/AI; if a later failure
 * or new state transition (`FAILED` / `RETRY_REQUIRED` / new submission) occurs, the banner
 * automatically re-surfaces so a stale green success indicator never masks a later verified failure.
 */
object MainActivityUploadProgressHooks {

    private val mainHandler = Handler(Looper.getMainLooper())
    private const val BANNER_TAG = "sr_persistent_upload_progress_banner"
    private const val UPLOAD_NOTIF_CHANNEL_ID = "sr_upload_progress"
    private const val UPLOAD_NOTIF_ID = 9401

    @Volatile
    private var lastNotifKey: String = ""
    @Volatile
    private var lastNotifAtMs: Long = 0L
    @Volatile
    private var notifChannelCreated: Boolean = false

    private fun postOrUpdateUploadNotification(
        context: Context,
        title: String,
        body: String,
        isFailure: Boolean,
        progressPct: Int? = null
    ) {
        val key = "$title|$body|$isFailure|$progressPct"
        val now = System.currentTimeMillis()
        if (key == lastNotifKey && (now - lastNotifAtMs) < 1500L) return
        if (!isFailure && (now - lastNotifAtMs) < 400L && progressPct != 100) return
        lastNotifKey = key
        lastNotifAtMs = now
        runCatching {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !notifChannelCreated) {
                val ch = NotificationChannel(
                    UPLOAD_NOTIF_CHANNEL_ID,
                    "Evidence Upload Progress",
                    if (isFailure) NotificationManager.IMPORTANCE_DEFAULT else NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Shows evidence upload and 7-stage sync status"
                    setShowBadge(isFailure)
                }
                nm.createNotificationChannel(ch)
                notifChannelCreated = true
            }
            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val pi = PendingIntent.getActivity(
                context,
                UPLOAD_NOTIF_ID,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                android.app.Notification.Builder(context, UPLOAD_NOTIF_CHANNEL_ID)
            } else {
                @Suppress("DEPRECATION")
                android.app.Notification.Builder(context)
            }
            val notif = builder
                .setSmallIcon(if (isFailure) android.R.drawable.stat_notify_error else android.R.drawable.stat_sys_upload)
                .setContentTitle(if (!isFailure && progressPct != null) "$title · ${progressPct.coerceIn(0, 100)}%" else title)
                .setContentText(body)
                .setStyle(android.app.Notification.BigTextStyle().bigText(body))
                .setContentIntent(pi)
                .setOnlyAlertOnce(true)
                .setOngoing(!isFailure)
                .apply {
                    if (!isFailure && progressPct != null) {
                        setProgress(100, progressPct.coerceIn(0, 100), false)
                    } else {
                        setProgress(0, 0, false)
                    }
                }
                .build()
            nm.notify(UPLOAD_NOTIF_ID, notif)
        }
    }

    private fun cancelUploadNotification(context: Context) {
        runCatching {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            nm.cancel(UPLOAD_NOTIF_ID)
        }
    }
    private val collapsedStateByBanner = WeakHashMap<LinearLayout, Boolean>()
    private val diagExpandedByBanner = WeakHashMap<LinearLayout, Boolean>()
    private val collectorScopeByBanner = WeakHashMap<LinearLayout, CoroutineScope>()

    private data class DismissMarker(
        val updatedAtMs: Long,
        val stage: PipelineStage,
        val hadFailure: Boolean,
        val lastError: String
    )

    private val dismissedBySubmissionId = ConcurrentHashMap<String, DismissMarker>()
    private val dismissedByBatchId = ConcurrentHashMap<String, DismissMarker>()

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
    fun isDiagnosticsExpanded(banner: LinearLayout): Boolean = diagExpandedByBanner[banner] == true

    @JvmStatic
    fun setDiagnosticsExpanded(banner: LinearLayout, expanded: Boolean, context: Context) {
        diagExpandedByBanner[banner] = expanded
        refreshBanner(banner, context)
    }

    @JvmStatic
    fun clearDismissedForTesting() {
        dismissedBySubmissionId.clear()
        dismissedByBatchId.clear()
    }

    @JvmStatic
    fun hasActiveSubmission(context: Context): Boolean {
        val repoRecords = EvidencePipelineRepository.recordsFlow.value
        if (repoRecords.any { it.hasActiveWork || isFailureOrRetry(it) }) return true
        if (repoRecords.isNotEmpty()) return false
        val active = PersistentUploadQueueManager.getActiveBatchSnapshots(context)
        return active.any { it.hasActiveWork } || EvidenceProcessingManager.hasActiveSubmissions(context)
    }

    @JvmStatic
    fun showBatchUploadTracker(context: Context, submissionId: String) {
        EvidenceProcessingTrackerDialog(context, submissionId).show()
    }

    private fun isFailureOrRetry(record: EvidencePipelineRecord): Boolean {
        return record.retryRequired ||
            record.failureKind != UploadFailureKind.NONE ||
            record.lastError.isNotBlank() ||
            record.queueState == PersistentUploadQueueManager.States.UPLOAD_PAUSED ||
            record.queueState == PersistentUploadQueueManager.States.UPLOAD_RETRY_PENDING ||
            record.stages.any { it.status == StageStatus.FAILED || it.status == StageStatus.RETRY_REQUIRED }
    }

    private fun clearDismissMarkersFor(submissionId: String, batchId: String) {
        if (submissionId.isNotBlank()) dismissedBySubmissionId.remove(submissionId)
        if (batchId.isNotBlank()) dismissedByBatchId.remove(batchId)
    }

    private fun isDismissedAndUnchanged(record: EvidencePipelineRecord): Boolean {
        val marker = dismissedBySubmissionId[record.submissionId]
            ?: record.batchId.takeIf { it.isNotBlank() }?.let { dismissedByBatchId[it] }
            ?: return false
        val nowFailure = isFailureOrRetry(record)
        // Clear stale dismiss markers if a failure was cleared via manual retry.
        if (!nowFailure && marker.hadFailure) {
            clearDismissMarkersFor(record.submissionId, record.batchId)
            return false
        }
        val hasLaterFailure = nowFailure && (
            !marker.hadFailure ||
                record.updatedAtMs > marker.updatedAtMs ||
                record.lastError != marker.lastError ||
                record.currentStage != marker.stage
            )
        if (hasLaterFailure) {
            clearDismissMarkersFor(record.submissionId, record.batchId)
            return false
        }
        return true
    }

    private fun isSnapshotDismissedAndUnchanged(snap: BatchUploadProgressSnapshot): Boolean {
        val marker = dismissedBySubmissionId[snap.primarySubmissionId]
            ?: snap.batchId.takeIf { it.isNotBlank() }?.let { dismissedByBatchId[it] }
            ?: snap.items.firstNotNullOfOrNull { dismissedBySubmissionId[it.submissionId] }
            ?: return false
        val nowFailure = snap.failedImages > 0 ||
            snap.stalledImages > 0 ||
            snap.queuedOfflineImages > 0 ||
            snap.shortErrorDescription.isNotBlank()
        if (!nowFailure && marker.hadFailure) {
            clearDismissMarkersFor(snap.primarySubmissionId, snap.batchId)
            snap.items.forEach { dismissedBySubmissionId.remove(it.submissionId) }
            return false
        }
        val hasLaterFailure = nowFailure && (
            !marker.hadFailure ||
                snap.shortErrorDescription != marker.lastError ||
                snap.pipelineStage != marker.stage
            )
        if (hasLaterFailure) {
            clearDismissMarkersFor(snap.primarySubmissionId, snap.batchId)
            snap.items.forEach { dismissedBySubmissionId.remove(it.submissionId) }
            return false
        }
        return true
    }

    /**
     * Attaches a compact, collapsible, dismissible progress banner into [hostContainer]
     * (e.g. `mainVert` below `header` and above `contentScroll` / `nav`) so active uploads
     * and failures remain visible across screens without covering the header or primary navigation.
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

        val refreshRunnable = Runnable { refreshBanner(banner, context) }
        val scheduleCoalescedRefresh = {
            mainHandler.removeCallbacks(refreshRunnable)
            mainHandler.post(refreshRunnable)
        }
        val queueListener: (PersistentUploadQueueManager.QueuedUploadRecord) -> Unit = {
            scheduleCoalescedRefresh()
        }
        val evListener: (EvidenceProcessingManager.EvidenceRecord) -> Unit = {
            scheduleCoalescedRefresh()
        }
        val progressListener: (EvidenceProcessingManager.ProgressEvent) -> Unit = {
            scheduleCoalescedRefresh()
        }

        var attachJob: Job? = null

        banner.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                PersistentUploadQueueManager.addListener(queueListener)
                EvidenceProcessingManager.addListener(evListener)
                EvidenceProcessingManager.addProgressListener(progressListener)

                collectorScopeByBanner.remove(banner)?.cancel()
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
                collectorScopeByBanner[banner] = scope
                attachJob?.cancel()
                attachJob = scope.launch {
                    EvidencePipelineRepository.recordsFlow.collectLatest { records ->
                        renderFromRecords(banner, context, records)
                    }
                }
                scope.launch(Dispatchers.IO) {
                    EvidencePipelineRepository.refreshFromDb(context)
                }
                refreshBanner(banner, context)
            }

            override fun onViewDetachedFromWindow(v: View) {
                PersistentUploadQueueManager.removeListener(queueListener)
                EvidenceProcessingManager.removeListener(evListener)
                EvidenceProcessingManager.removeProgressListener(progressListener)
                attachJob?.cancel()
                attachJob = null
                collectorScopeByBanner.remove(banner)?.cancel()
            }
        })

        val safeIdx = insertIndex.coerceIn(0, hostContainer.childCount)
        hostContainer.addView(banner, safeIdx)
        refreshBanner(banner, context)
        return banner
    }

    @JvmStatic
    fun refreshBanner(banner: LinearLayout, context: Context) {
        val records = EvidencePipelineRepository.recordsFlow.value.ifEmpty {
            EvidencePipelineRepository.getAllRecords(context)
        }
        renderFromRecords(banner, context, records)
    }

    private fun renderFromRecords(
        banner: LinearLayout,
        context: Context,
        records: List<EvidencePipelineRecord>
    ) {
        val eligibleRecords = records.filter { rec ->
            (rec.hasActiveWork || isFailureOrRetry(rec)) && !isDismissedAndUnchanged(rec)
        }
        // Prioritize failed / retry-required records so a stale green state can never mask a failure.
        val primaryRecord = eligibleRecords.firstOrNull { isFailureOrRetry(it) }
            ?: eligibleRecords.firstOrNull()

        val snapshots = PersistentUploadQueueManager.getActiveBatchSnapshots(context)
        val primarySnapshot = if (primaryRecord != null) {
            snapshots.firstOrNull { snap ->
                snap.batchId == primaryRecord.batchId ||
                    snap.items.any { it.submissionId == primaryRecord.submissionId }
            } ?: PersistentUploadQueueManager.getBatchSnapshot(context, primaryRecord.submissionId)
        } else {
            snapshots.firstOrNull { snap ->
                (snap.hasActiveWork || snap.failedImages > 0 || snap.stalledImages > 0 || snap.queuedOfflineImages > 0) &&
                    !isSnapshotDismissedAndUnchanged(snap)
            }
        }

        if (primaryRecord == null && primarySnapshot == null) {
            cancelUploadNotification(context)
            banner.visibility = View.GONE
            banner.removeAllViews()
            collapsedStateByBanner.remove(banner)
            diagExpandedByBanner.remove(banner)
            return
        }

        val p = EverydayTropicalTheme.palette(context)
        val collapsed = isBannerCollapsed(banner)
        val diagExpanded = isDiagnosticsExpanded(banner)
        banner.visibility = View.GONE
        banner.removeAllViews()

        val failedCount = primarySnapshot?.failedImages ?: if (primaryRecord != null && isFailureOrRetry(primaryRecord) && primaryRecord.transport.transferState == ImageTransferState.FAILED) 1 else 0
        val stalledCount = primarySnapshot?.stalledImages ?: if (primaryRecord?.transport?.transferState == ImageTransferState.STALLED_RETRYING) 1 else 0
        val offlineCount = primarySnapshot?.queuedOfflineImages ?: if (primaryRecord?.transport?.transferState == ImageTransferState.QUEUED_OFFLINE) 1 else 0
        val hasFailure = failedCount > 0 || primaryRecord?.retryRequired == true ||
            primaryRecord?.stages?.any { it.status == StageStatus.FAILED || it.status == StageStatus.RETRY_REQUIRED } == true
        val hasWarning = !hasFailure && (offlineCount > 0 || stalledCount > 0 ||
            primaryRecord?.transport?.syncFidelity == FirestoreInlineEvidenceCodec.SYNC_FIDELITY_PREVIEW)

        val evLabel = primaryRecord?.evidenceId?.takeIf { it.isNotBlank() } ?: primaryRecord?.submissionId ?: "Evidence"
        val notifTitle = when {
            failedCount > 0 -> "$failedCount image(s) failed · $evLabel"
            hasFailure -> "Upload retry required · $evLabel"
            offlineCount > 0 -> "Queued offline · $evLabel"
            stalledCount > 0 -> "Upload stalled · $evLabel"
            else -> "Uploading · $evLabel"
        }
        val notifStage = primaryRecord?.currentStage?.let { "Stage ${it.ordinal + 1}/7 · ${it.displayName}" } ?: "Syncing"
        val notifErr = primaryRecord?.lastError?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""
        val progressPct = if (!hasFailure && primaryRecord != null && primaryRecord.currentStage != PipelineStage.entries.last()) {
            val total = primaryRecord.transport.totalBytes.coerceAtLeast(1L)
            val sent = primaryRecord.transport.bytesTransferred.coerceIn(0L, total)
            ((sent * 100L) / total).toInt().coerceIn(0, 100)
        } else null
        postOrUpdateUploadNotification(context, notifTitle, "$notifStage$notifErr", hasFailure, progressPct)

        val (strokeHex, fillHex) = when {
            hasFailure -> p.error to p.errorSoft
            hasWarning -> p.amber to p.amberSoft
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

        val evidenceDisplayName = primaryRecord?.fileName?.ifBlank { primaryRecord.evidenceId }
            ?: primarySnapshot?.items?.firstOrNull()?.displayName?.ifBlank { primarySnapshot.primarySubmissionId }
            ?: "Evidence"
        val activeStage = primaryRecord?.currentStage ?: primarySnapshot?.pipelineStage ?: PipelineStage.PREPARING_EVIDENCE
        val provider = primaryRecord?.transport?.provider
            ?: primarySnapshot?.items?.firstOrNull()?.uploadProvider
            ?: UploadProvider.NONE
        val opState = primaryRecord?.transport?.firestoreOpState
            ?: primarySnapshot?.items?.firstOrNull()?.firestoreOpState
            ?: FirestoreWriteOpState.IDLE
        val syncFidelity = primaryRecord?.transport?.syncFidelity
            ?: primarySnapshot?.items?.firstOrNull()?.syncFidelity
            ?: ""
        val isPreviewOnly = syncFidelity == FirestoreInlineEvidenceCodec.SYNC_FIDELITY_PREVIEW
        val isFirestoreInline = provider == UploadProvider.FIRESTORE_INLINE
        val totalBytes = primaryRecord?.originalByteSize ?: primarySnapshot?.totalBytes ?: 0L
        val formattedBytesSummary = primarySnapshot?.formattedBytesSummary
            ?: "${ImageUploadTelemetry.formatBytes(primaryRecord?.transport?.bytesTransferred ?: 0L)} / ${ImageUploadTelemetry.formatBytes(totalBytes)} · ${primaryRecord?.transport?.transferPercent ?: 0}%"

        val bytesOnlySummary = ImageUploadTelemetry.formatBytes(totalBytes)
        val titleText = when {
            failedCount > 0 ->
                if (isFirestoreInline) {
                    "$failedCount image(s) failed · $evidenceDisplayName · $bytesOnlySummary"
                } else {
                    "$failedCount image(s) failed · $evidenceDisplayName · $formattedBytesSummary"
                }
            primaryRecord?.retryRequired == true ->
                "Retry required · $evidenceDisplayName · Stage ${activeStage.stepNumber}/7"
            offlineCount > 0 ->
                if (isFirestoreInline) {
                    "Upload paused · $evidenceDisplayName · $bytesOnlySummary"
                } else {
                    "Upload paused · $evidenceDisplayName · $formattedBytesSummary"
                }
            stalledCount > 0 ->
                if (isFirestoreInline) {
                    "Stalled · $evidenceDisplayName · $bytesOnlySummary"
                } else {
                    "Stalled · $evidenceDisplayName · $formattedBytesSummary"
                }
            isPreviewOnly ->
                "$evidenceDisplayName · Preview Synced (Original Retained Locally)"
            isFirestoreInline -> when (opState) {
                FirestoreWriteOpState.WRITING_EVIDENCE,
                FirestoreWriteOpState.WAITING_FOR_COMMIT ->
                    "$evidenceDisplayName · ${opState.label} (${ImageUploadTelemetry.formatBytes(totalBytes)})"
                FirestoreWriteOpState.COMMIT_ACKNOWLEDGED ->
                    "$evidenceDisplayName · Stage ${activeStage.stepNumber}/7 · Committed (${ImageUploadTelemetry.formatBytes(totalBytes)})"
                else ->
                    "$evidenceDisplayName · Stage ${activeStage.stepNumber}/7: ${activeStage.displayName}"
            }
            (primarySnapshot?.remainingImages ?: 0) > 0 -> when {
                primarySnapshot?.items?.any { it.transferState == ImageTransferState.UPLOADING && it.uploadedBytes > 0L } == true ->
                    "$evidenceDisplayName · Uploading ${primarySnapshot.uploadedImages}/${primarySnapshot.totalImages} · $formattedBytesSummary"
                primarySnapshot?.items?.any { it.transferState == ImageTransferState.UPLOADING } == true ->
                    "$evidenceDisplayName · Connecting · $formattedBytesSummary"
                else ->
                    "$evidenceDisplayName · Queued · $formattedBytesSummary"
            }
            else ->
                "$evidenceDisplayName · Stage ${activeStage.stepNumber}/7: ${activeStage.displayName}"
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
                rightMargin = dp(context, 4f)
            }
        })

        val showRetryBtn = hasFailure || hasWarning || (primaryRecord != null && isFailureOrRetry(primaryRecord))
        if (showRetryBtn) {
            topRow.addView(TextView(context).apply {
                tag = "sr_banner_retry_btn"
                text = "Retry"
                textSize = 11f
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(p.onAccent))
                setPadding(dp(context, 8f), dp(context, 4f), dp(context, 8f), dp(context, 4f))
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
                    val subId = primaryRecord?.submissionId ?: primarySnapshot?.primarySubmissionId.orEmpty()
                    if (subId.isNotBlank()) {
                        EvidencePipelineRepository.manualRetry(context, subId)
                    }
                    if (primarySnapshot != null && primarySnapshot.totalImages > 1) {
                        PersistentUploadQueueManager.retryFailedImagesInBatch(context, primarySnapshot.batchId)
                    }
                    refreshBanner(banner, context)
                }
            })
        }

        val targetSubId = primaryRecord?.submissionId ?: primarySnapshot?.primarySubmissionId.orEmpty()
        topRow.addView(TextView(context).apply {
            tag = "sr_banner_details_btn"
            text = "Details"
            textSize = 11f
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(strokeHex))
            setPadding(dp(context, 5f), dp(context, 4f), dp(context, 5f), dp(context, 4f))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = dp(context, 2f) }
            setOnClickListener {
                if (targetSubId.isNotBlank()) {
                    showBatchUploadTracker(context, targetSubId)
                }
            }
        })

        topRow.addView(TextView(context).apply {
            tag = "sr_banner_diag_btn"
            text = if (diagExpanded) "Diag ▴" else "Diag ▾"
            contentDescription = "Toggle upload diagnostics"
            textSize = 11f
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(p.teal))
            setPadding(dp(context, 5f), dp(context, 4f), dp(context, 5f), dp(context, 4f))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = dp(context, 2f) }
            setOnClickListener {
                setDiagnosticsExpanded(banner, !diagExpanded, context)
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
            setPadding(dp(context, 5f), dp(context, 2f), dp(context, 4f), dp(context, 2f))
            setOnClickListener {
                setBannerCollapsed(banner, !collapsed, context)
            }
        })

        topRow.addView(TextView(context).apply {
            tag = "sr_banner_dismiss_btn"
            text = "✕"
            contentDescription = "Dismiss upload banner without cancelling"
            textSize = 13f
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(p.textSecondary))
            gravity = Gravity.CENTER
            setPadding(dp(context, 6f), dp(context, 2f), dp(context, 4f), dp(context, 2f))
            setOnClickListener {
                if (primaryRecord != null) {
                    val marker = DismissMarker(
                        updatedAtMs = primaryRecord.updatedAtMs,
                        stage = primaryRecord.currentStage,
                        hadFailure = isFailureOrRetry(primaryRecord),
                        lastError = primaryRecord.lastError
                    )
                    dismissedBySubmissionId[primaryRecord.submissionId] = marker
                    if (primaryRecord.batchId.isNotBlank()) {
                        dismissedByBatchId[primaryRecord.batchId] = marker
                        records.filter { it.batchId == primaryRecord.batchId }.forEach { sib ->
                            dismissedBySubmissionId[sib.submissionId] = DismissMarker(
                                updatedAtMs = maxOf(sib.updatedAtMs, primaryRecord.updatedAtMs),
                                stage = sib.currentStage,
                                hadFailure = isFailureOrRetry(sib),
                                lastError = sib.lastError
                            )
                        }
                    }
                } else if (primarySnapshot != null) {
                    val marker = DismissMarker(
                        updatedAtMs = System.currentTimeMillis(),
                        stage = primarySnapshot.pipelineStage,
                        hadFailure = primarySnapshot.failedImages > 0 ||
                            primarySnapshot.stalledImages > 0 ||
                            primarySnapshot.queuedOfflineImages > 0 ||
                            primarySnapshot.shortErrorDescription.isNotBlank(),
                        lastError = primarySnapshot.shortErrorDescription
                    )
                    dismissedBySubmissionId[primarySnapshot.primarySubmissionId] = marker
                    if (primarySnapshot.batchId.isNotBlank()) {
                        dismissedByBatchId[primarySnapshot.batchId] = marker
                    }
                    primarySnapshot.items.forEach { item ->
                        dismissedBySubmissionId[item.submissionId] = marker
                    }
                }
                banner.visibility = View.GONE
            }
        })
        banner.addView(topRow)

        if (collapsed) {
            return
        }

        // Transport progress bar: determinate for Cloud Storage/Proxy, indeterminate ONLY during active Firestore write/commit.
        banner.addView(ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            tag = "sr_banner_progress_bar"
            max = 100
            if (isFirestoreInline) {
                val writing = (opState == FirestoreWriteOpState.WRITING_EVIDENCE ||
                    opState == FirestoreWriteOpState.WAITING_FOR_COMMIT) &&
                    !hasFailure && offlineCount == 0
                isIndeterminate = writing
                progress = if (opState == FirestoreWriteOpState.COMMIT_ACKNOWLEDGED && !hasFailure) 100 else 0
            } else {
                isIndeterminate = false
                progress = primarySnapshot?.overallUploadPercent ?: primaryRecord?.transport?.transferPercent ?: 0
            }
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

        // Error label (sanitized)
        val rawErr = primaryRecord?.lastError?.takeIf { it.isNotBlank() }
            ?: primarySnapshot?.shortErrorDescription.orEmpty()
        val displayErr = UploadDiagnosticsPanelView.sanitizeDiagnosticError(
            if (rawErr.isNotBlank()) ImageUploadTelemetry.formatUserFacingError(rawErr).ifBlank { rawErr } else ""
        )
        if (displayErr.isNotBlank()) {
            banner.addView(TextView(context).apply {
                tag = "sr_banner_error_label"
                text = displayErr
                textSize = 11.5f
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(if (hasFailure) p.error else p.amber))
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, 0, 0, dp(context, 3f))
            })
        }

        // Status meta row: Stage X/7 + Receipt + Retry status
        val metaRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val retryText = when {
            primaryRecord?.retryRequired == true -> "Retry required"
            (primaryRecord?.retryCount ?: 0) > 0 -> "Retry ${primaryRecord!!.retryCount}/${primaryRecord.maxAutoRetries}"
            else -> ""
        }
        val stageSuffix = listOfNotNull(
            if (isFirestoreInline && opState != FirestoreWriteOpState.IDLE) opState.label else null,
            retryText.takeIf { it.isNotBlank() },
            when {
                hasFailure -> "Failed"
                offlineCount > 0 -> "Paused"
                else -> null
            }
        ).joinToString(" · ")

        metaRow.addView(TextView(context).apply {
            tag = "sr_banner_stage_label"
            text = "Stage ${activeStage.stepNumber}/7 · ${activeStage.displayName}" +
                if (stageSuffix.isNotBlank()) " · $stageSuffix" else ""
            textSize = 11f
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(p.textSecondary))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(context, 6f)
            }
        })

        val receiptConfirmed = primaryRecord?.isReceiptConfirmed == true ||
            primarySnapshot?.items?.all { it.serverAcknowledgement.isNotBlank() } == true
        metaRow.addView(TextView(context).apply {
            tag = "sr_banner_receipt_badge"
            text = if (receiptConfirmed) "Receipt Confirmed" else "Receipt Pending"
            textSize = 10f
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(if (receiptConfirmed) p.green else p.amber))
            setPadding(dp(context, 6f), dp(context, 2f), dp(context, 6f), dp(context, 2f))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(context, 6f).toFloat()
                setColor(Color.parseColor(if (receiptConfirmed) p.greenSoft else p.amberSoft))
            }
        })
        banner.addView(metaRow)

        if (diagExpanded) {
            val diagView = UploadDiagnosticsPanelView(context, initiallyExpanded = true).apply {
                tag = "sr_banner_diagnostics_panel"
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(context, 6f) }
            }
            if (primaryRecord != null) {
                diagView.bind(primaryRecord)
            } else if (primarySnapshot?.items?.firstOrNull() != null) {
                diagView.bindFromBatchItem(primarySnapshot.items.first(), primarySnapshot)
            }
            banner.addView(diagView)
        }
    }
}
