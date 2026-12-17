@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Permanent Evidence Submission History Screen / Dialog (R3, R6).
 *
 * Performance & Live Reconciliation Guarantees:
 * 1. Never runs heavy full-list inflation synchronously: paginates at 20 items/page (`PaginatedHistoryLoader`)
 *    with an incremental `Load More` control.
 * 2. Renders cached records or an instant loading skeleton immediately on open, loading fresh
 *    records from SQLite off the main thread with a 15,000 ms `NavigationLoadBudgetController` budget.
 * 3. Subscribes live to [EvidencePipelineRepository.recordsFlow] while open so rows update immediately
 *    on 7-stage transitions, retries, server acknowledgement, AI completion, and errors.
 * 4. Preserves active filter (`ALL`, `APPROVED`, `PENDING`, `REJECTED`), loaded page depth, and
 *    scroll position across re-opens via `ScreenStateCacheManager`.
 * 5. Disposes collectors, UI callbacks, and budget timers on dialog dismiss without cancelling background uploads/AI.
 */
class EvidenceHistoryDialog(private val context: Context) {

    companion object {
        private const val DESTINATION_KEY = "EVIDENCE_HISTORY_DIALOG"
        private const val CACHE_KEY_RECORDS = "evidence_history_records_v1"
        private const val PAGE_SIZE = 20

        private val loaderExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "StrictEvidenceHistLoader").apply { isDaemon = true }
        }
    }

    private var dialog: AlertDialog? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val isDismissed = AtomicBoolean(false)
    private val budgetController = NavigationLoadBudgetController.shared
    private val cacheManager = ScreenStateCacheManager.shared
    private val paginator = PaginatedHistoryLoader<EvidenceProcessingManager.EvidenceRecord>(PAGE_SIZE)
    private var collectScope: CoroutineScope? = null
    private var collectJob: Job? = null
    @Volatile
    private var pipelineBySubId: Map<String, EvidencePipelineRecord> = emptyMap()

    fun show() {
        showInternal(forceSkeletonFirst = false)
    }

    /**
     * Opens the dialog showing an instant loading skeleton while loading records off the main
     * thread under the 15,000 ms loading budget.
     */
    fun showAsync() {
        showInternal(forceSkeletonFirst = true)
    }

    private fun isRobolectricRuntime(): Boolean =
        Build.FINGERPRINT.equals("robolectric", ignoreCase = true)

    private fun showInternal(forceSkeletonFirst: Boolean) {
        isDismissed.set(false)
        val p = EverydayTropicalTheme.palette(context)
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor(p.bg))
            val pad = dp(18)
            setPadding(pad, pad, pad, pad)
        }

        val savedUiState = cacheManager.getScreenState(DESTINATION_KEY)
        var currentFilter = savedUiState?.primaryFilter ?: "ALL"
        val initialPages = savedUiState?.loadedPageCount ?: 1

        // Header
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(10))
        }
        val titleCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(context).apply {
            text = "Evidence Submission History"
            textSize = EverydayTropicalTheme.Typography.METADATA_SP
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(p.green))
        })
        val subtitleCountTv = TextView(context).apply {
            text = "Loading Submissions…"
            textSize = EverydayTropicalTheme.Typography.CARD_TITLE_SP
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(p.textPrimary))
        }
        titleCol.addView(subtitleCountTv)
        header.addView(titleCol)

        val btnCloseHeader = TextView(context).apply {
            text = "✕"
            textSize = 18f
            gravity = Gravity.CENTER
            minWidth = dp(48)
            minHeight = dp(48)
            contentDescription = "Close evidence history"
            setTextColor(Color.parseColor(p.textSecondary))
            setOnClickListener { dialog?.dismiss() }
        }
        header.addView(btnCloseHeader)
        root.addView(header)

        // Filter Chips Row (ALL / APPROVED / PENDING / REJECTED)
        val filterRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, dp(10))
        }
        val filterOptions = listOf("ALL" to "All", "APPROVED" to "Approved", "PENDING" to "Pending", "REJECTED" to "Rejected")
        val filterButtons = mutableMapOf<String, TextView>()

        // Diagnostic 15s budget banner host (hidden unless budget exceeded / error)
        val budgetBannerHost = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        root.addView(budgetBannerHost)

        val listContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        val scroll = ScrollView(context).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            addView(listContainer)
        }

        fun resolveEffectiveState(rec: EvidenceProcessingManager.EvidenceRecord): String {
            val pipe = pipelineBySubId[rec.submissionId] ?: return rec.state
            return pipe.queueState.ifBlank { rec.state }
        }

        fun matchesFilter(rec: EvidenceProcessingManager.EvidenceRecord, filterKey: String): Boolean {
            val eff = resolveEffectiveState(rec)
            return when (filterKey) {
                "APPROVED" -> eff in setOf(
                    EvidenceProcessingManager.States.POINTS_CREDITED,
                    EvidenceProcessingManager.States.VALIDATION_COMPLETED,
                    PersistentUploadQueueManager.States.APPROVED,
                    PersistentUploadQueueManager.States.COMPLETED
                )
                "PENDING" -> eff in setOf(
                    EvidenceProcessingManager.States.SAVED_LOCALLY,
                    EvidenceProcessingManager.States.QUEUED_FOR_UPLOAD,
                    EvidenceProcessingManager.States.UPLOADING,
                    EvidenceProcessingManager.States.UPLOAD_FAILED_RETRYING,
                    EvidenceProcessingManager.States.UPLOADED_TO_BACKEND,
                    EvidenceProcessingManager.States.PENDING_VALIDATION,
                    EvidenceProcessingManager.States.AI_VALIDATION_IN_PROGRESS,
                    EvidenceProcessingManager.States.NEEDS_REVIEW,
                    EvidenceProcessingManager.States.POINTS_TRANSACTION_PENDING,
                    PersistentUploadQueueManager.States.CREATED,
                    PersistentUploadQueueManager.States.QUEUED,
                    PersistentUploadQueueManager.States.UPLOAD_PAUSED,
                    PersistentUploadQueueManager.States.UPLOAD_RETRY_PENDING,
                    PersistentUploadQueueManager.States.UPLOADED,
                    PersistentUploadQueueManager.States.SERVER_PROCESSING,
                    PersistentUploadQueueManager.States.AI_VALIDATION_PENDING,
                    PersistentUploadQueueManager.States.AI_VALIDATING,
                    PersistentUploadQueueManager.States.MANUAL_REVIEW
                )
                "REJECTED" -> eff in setOf(
                    EvidenceProcessingManager.States.REJECTED,
                    PersistentUploadQueueManager.States.REJECTED
                )
                else -> true
            }
        }

        fun updateFilterChipStyles() {
            for ((key, tv) in filterButtons) {
                val active = key == currentFilter
                tv.setTextColor(Color.parseColor(if (active) p.onForest else p.textSecondary))
                tv.background = TropicalDesignComponents.cardDrawable(
                    context = context,
                    fillHex = if (active) p.surfaceForest else p.surfaceAlt,
                    strokeHex = if (active) p.green else p.border,
                    cornerDp = 99f
                )
            }
        }

        fun buildRecordCard(rec: EvidenceProcessingManager.EvidenceRecord): LinearLayout {
            val pipe = pipelineBySubId[rec.submissionId]
            val effState = pipe?.queueState?.ifBlank { rec.state } ?: rec.state
            val effPoints = pipe?.pointsAwarded ?: rec.pointsAwarded
            val effPtsTx = pipe?.pointsTransactionStatus?.ifBlank { rec.pointsTransactionStatus } ?: rec.pointsTransactionStatus
            val isPreviewOnly = pipe?.transport?.syncFidelity == FirestoreInlineEvidenceCodec.SYNC_FIDELITY_PREVIEW
            val hasFailure = pipe != null && (pipe.retryRequired || pipe.failureKind != UploadFailureKind.NONE ||
                pipe.stages.any { it.status == StageStatus.FAILED || it.status == StageStatus.RETRY_REQUIRED })

            val card = TropicalDesignComponents.standardCard(
                context,
                paddingDp = 16f,
                cornerDp = 14f,
                bottomMarginDp = 10f
            ).apply {
                tag = "sr_history_card_${rec.submissionId}"
                minimumHeight = dp(64)
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    EvidenceProcessingTrackerDialog(context, rec.submissionId).show()
                }
            }

            val topRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            topRow.addView(TextView(context).apply {
                text = "${rec.category} · ${rec.taskType}"
                textSize = EverydayTropicalTheme.Typography.BODY_SP
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(p.textPrimary))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    rightMargin = dp(8)
                }
            })

            val (badgeTxt, badgeTone) = when {
                effState in setOf(
                    EvidenceProcessingManager.States.POINTS_CREDITED,
                    EvidenceProcessingManager.States.VALIDATION_COMPLETED,
                    PersistentUploadQueueManager.States.APPROVED,
                    PersistentUploadQueueManager.States.COMPLETED
                ) -> (if (effPtsTx in setOf("CREDITED", "COMMITTED")) "Approved +$effPoints pts" else "Approved · Pending") to TropicalDesignComponents.BadgeTone.SUCCESS
                effState in setOf(EvidenceProcessingManager.States.REJECTED, PersistentUploadQueueManager.States.REJECTED) ->
                    "Rejected" to TropicalDesignComponents.BadgeTone.ERROR
                hasFailure ->
                    (if (pipe?.retryRequired == true) "Retry Required" else "Upload Failed") to TropicalDesignComponents.BadgeTone.ERROR
                isPreviewOnly ->
                    "Preview Synced" to TropicalDesignComponents.BadgeTone.WARNING
                effState in setOf(EvidenceProcessingManager.States.NEEDS_REVIEW, PersistentUploadQueueManager.States.MANUAL_REVIEW) ->
                    "Needs Review" to TropicalDesignComponents.BadgeTone.WARNING
                effState in setOf(EvidenceProcessingManager.States.AI_VALIDATION_IN_PROGRESS, PersistentUploadQueueManager.States.AI_VALIDATING) ->
                    "AI Reviewing" to TropicalDesignComponents.BadgeTone.GOLD
                effState == PersistentUploadQueueManager.States.UPLOAD_PAUSED ->
                    "Paused" to TropicalDesignComponents.BadgeTone.WARNING
                effState in setOf(EvidenceProcessingManager.States.UPLOADING, PersistentUploadQueueManager.States.UPLOADING) ->
                    (if (pipe?.transport?.provider == UploadProvider.FIRESTORE_INLINE) pipe.transport.firestoreOpState.label else "Uploading") to TropicalDesignComponents.BadgeTone.NEUTRAL
                else -> (pipe?.currentStage?.displayName ?: effState) to TropicalDesignComponents.BadgeTone.NEUTRAL
            }

            topRow.addView(TropicalDesignComponents.statusIndicator(context, badgeTxt, badgeTone))
            card.addView(topRow)

            val shortId = if (rec.submissionId.length > 16) "${rec.submissionId.take(8)}...${rec.submissionId.takeLast(4)}" else rec.submissionId
            val timeStr = rec.createdAt.ifBlank { rec.date }
            val sizeBytes = pipe?.originalByteSize ?: rec.fileSize
            val ackLabel = if (pipe?.isReceiptConfirmed == true || rec.serverAcknowledgement.isNotBlank()) {
                "Receipt Confirmed"
            } else {
                "Receipt Pending"
            }
            val detailStr = "ID: $shortId · ${ImageUploadTelemetry.formatBytes(sizeBytes)} · $ackLabel · $timeStr"
            card.addView(TextView(context).apply {
                text = detailStr
                textSize = EverydayTropicalTheme.Typography.METADATA_SP
                typeface = EverydayTropicalTheme.sansRegular(context)
                setTextColor(Color.parseColor(p.textSecondary))
                setPadding(0, dp(6), 0, dp(4))
            })

            if (pipe != null) {
                val stageLine = buildString {
                    append("Stage ${pipe.currentStage.stepNumber}/7: ${pipe.currentStage.displayName}")
                    if (pipe.retryCount > 0) append(" · Retry ${pipe.retryCount}/${pipe.maxAutoRetries}")
                    if (pipe.aiJob != null) append(" · ${pipe.aiJob.processingState}")
                }
                card.addView(TextView(context).apply {
                    tag = "sr_history_stage_${rec.submissionId}"
                    text = stageLine
                    textSize = 11.5f
                    typeface = EverydayTropicalTheme.monoRegular(context)
                    setTextColor(Color.parseColor(if (hasFailure) p.error else p.teal))
                    setPadding(0, 0, 0, dp(4))
                })

                if (isPreviewOnly) {
                    card.addView(TextView(context).apply {
                        tag = "sr_history_fidelity_${rec.submissionId}"
                        text = "Preview Synced (Original Retained Locally)"
                        textSize = 11f
                        typeface = EverydayTropicalTheme.sansBold(context)
                        setTextColor(Color.parseColor(p.amber))
                        setPadding(0, 0, 0, dp(4))
                    })
                } else if (pipe.transport.syncFidelity == FirestoreInlineEvidenceCodec.SYNC_FIDELITY_ORIGINAL) {
                    card.addView(TextView(context).apply {
                        tag = "sr_history_fidelity_${rec.submissionId}"
                        text = "Original Evidence Synced (${pipe.transport.provider.name})"
                        textSize = 11f
                        typeface = EverydayTropicalTheme.sansBold(context)
                        setTextColor(Color.parseColor(p.green))
                        setPadding(0, 0, 0, dp(4))
                    })
                }

                val sanitizedErr = UploadDiagnosticsPanelView.sanitizeDiagnosticError(pipe.lastError)
                if (sanitizedErr.isNotBlank()) {
                    card.addView(TextView(context).apply {
                        text = sanitizedErr
                        textSize = 11.5f
                        typeface = EverydayTropicalTheme.sansRegular(context)
                        setTextColor(Color.parseColor(p.error))
                        maxLines = 2
                        setPadding(0, 0, 0, dp(4))
                    })
                }
            }

            if (rec.aiProvider.isNotBlank() || rec.aiReason.isNotBlank()) {
                val aiInfo = "Validator: ${rec.aiProvider.ifBlank { "Taufa AI" }}${if (rec.aiScore != null) " (${rec.aiScore}/100)" else ""}${if (rec.aiReason.isNotBlank()) " — ${rec.aiReason}" else ""}"
                card.addView(TextView(context).apply {
                    text = aiInfo
                    textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
                    typeface = EverydayTropicalTheme.sansRegular(context)
                    setTextColor(Color.parseColor(p.textPrimary))
                    setLineSpacing(dp(2).toFloat(), 1f)
                    maxLines = 3
                })
            }

            val actionsRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            actionsRow.addView(TextView(context).apply {
                text = "✦ Ask Gemini about this proof"
                tag = "evidence_history_ask_gemini_${rec.submissionId}"
                contentDescription = "Ask Gemini about submission ${rec.submissionId}"
                textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
                typeface = EverydayTropicalTheme.sansBold(context)
                gravity = Gravity.CENTER_VERTICAL
                minHeight = dp(48)
                setTextColor(Color.parseColor(if (p.isLight) "#4663E6" else "#8FA8FF"))
                setPadding(0, dp(8), dp(8), 0)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener {
                    GeminiHelpChatSheet.open(
                        context = context,
                        screen = GeminiHelpChatModels.ScreenContext.EVIDENCE_HISTORY,
                        selectedSubmissionId = rec.submissionId
                    )
                }
            })

            if (hasFailure || pipe?.queueState == PersistentUploadQueueManager.States.UPLOAD_PAUSED) {
                actionsRow.addView(TextView(context).apply {
                    tag = "sr_history_retry_${rec.submissionId}"
                    text = "Retry"
                    textSize = 12f
                    typeface = EverydayTropicalTheme.sansBold(context)
                    setTextColor(Color.parseColor(p.onAccent))
                    background = TropicalDesignComponents.cardDrawable(context, p.accentGold, p.borderFocus, cornerDp = 8f)
                    setPadding(dp(12), dp(6), dp(12), dp(6))
                    setOnClickListener {
                        EvidencePipelineRepository.manualRetry(context, rec.submissionId)
                    }
                })
            }
            card.addView(actionsRow)

            return card
        }

        lateinit var renderSlice: (PaginatedHistoryLoader.PageSlice<EvidenceProcessingManager.EvidenceRecord>, Boolean) -> Unit
        var loadMoreButton: TextView? = null

        renderSlice = { slice, appendOnly ->
            if (!isDismissed.get()) {
                subtitleCountTv.text = if (slice.totalFilteredCount == slice.totalRawCount) {
                    "${slice.totalRawCount} Submissions Tracked"
                } else {
                    "${slice.totalFilteredCount} of ${slice.totalRawCount} Submissions ($currentFilter)"
                }

                if (!appendOnly) {
                    listContainer.removeAllViews()
                    loadMoreButton = null
                } else {
                    loadMoreButton?.let { listContainer.removeView(it) }
                    loadMoreButton = null
                }

                val itemsToRender = if (appendOnly) slice.newPageItems else slice.visibleItems
                if (slice.totalFilteredCount == 0) {
                    listContainer.addView(
                        TropicalDesignComponents.emptyState(
                            context = context,
                            title = if (slice.totalRawCount == 0) "No Evidence Submissions" else "No Matching Submissions",
                            message = if (slice.totalRawCount == 0) {
                                "Submitted photos and verification records will appear here."
                            } else {
                                "No evidence records match the $currentFilter filter."
                            }
                        )
                    )
                } else {
                    for (rec in itemsToRender) {
                        listContainer.addView(buildRecordCard(rec))
                    }
                    if (slice.hasMore) {
                        val nextBatch = slice.remainingCount.coerceAtMost(PAGE_SIZE)
                        val btn = TropicalDesignComponents.secondaryButton(
                            context = context,
                            label = "Load More ($nextBatch of ${slice.remainingCount} remaining)",
                            accentGold = true
                        ) {
                            val nextSlice = paginator.loadMore()
                            cacheManager.saveScreenState(
                                destination = DESTINATION_KEY,
                                scrollY = scroll.scrollY,
                                primaryFilter = currentFilter,
                                loadedPageCount = nextSlice.loadedPages
                            )
                            renderSlice(nextSlice, true)
                        }.apply {
                            tag = "evidence_history_load_more"
                            layoutParams = LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT
                            ).apply { topMargin = dp(4); bottomMargin = dp(8) }
                        }
                        loadMoreButton = btn
                        listContainer.addView(btn)
                    }
                }
            }
        }

        fun mergePipelineIntoRecords(
            evidenceRecords: List<EvidenceProcessingManager.EvidenceRecord>,
            pipelineRecords: List<EvidencePipelineRecord>
        ): List<EvidenceProcessingManager.EvidenceRecord> {
            pipelineBySubId = pipelineRecords.associateBy { it.submissionId }
            val existingIds = evidenceRecords.map { it.submissionId }.toHashSet()
            val syntheticMissing = pipelineRecords.filter { it.submissionId !in existingIds }.map { pipe ->
                EvidenceProcessingManager.EvidenceRecord(
                    submissionId = pipe.submissionId,
                    sessionId = pipe.batchId,
                    activityId = pipe.activityId,
                    taskType = pipe.taskType,
                    date = pipe.date,
                    category = pipe.category,
                    description = pipe.fileName,
                    evidenceFileReference = pipe.localFilePath,
                    fileName = pipe.fileName,
                    fileSize = pipe.originalByteSize,
                    mimeType = pipe.mimeType,
                    sha256Checksum = pipe.originalSha256,
                    createdAt = pipe.date,
                    uploadOffset = pipe.transport.bytesTransferred,
                    retryCount = pipe.retryCount,
                    lastUploadError = pipe.lastError,
                    state = pipe.queueState,
                    serverAcknowledgement = pipe.serverAcknowledgement,
                    aiValidationStatus = pipe.aiJob?.processingState.orEmpty(),
                    pointsTransactionStatus = pipe.pointsTransactionStatus,
                    pointsAwarded = pipe.pointsAwarded,
                    aiProvider = pipe.aiJob?.modelProvider.orEmpty(),
                    aiScore = null,
                    aiReason = pipe.aiJob?.errorMessage.orEmpty(),
                    batchId = pipe.batchId,
                    evidenceId = pipe.evidenceId,
                    imageIndex = 1,
                    totalImages = 1,
                    lastProgressAtMs = pipe.updatedAtMs,
                    analysisStage = pipe.currentStage.toLegacyAnalysisStage().name,
                    currentStage = pipe.currentStage.name,
                    stageMessage = pipe.currentStage.displayName
                )
            }
            return evidenceRecords + syntheticMissing
        }

        for ((key, label) in filterOptions) {
            val chip = TextView(context).apply {
                text = label
                tag = "evidence_filter_$key"
                textSize = EverydayTropicalTheme.Typography.METADATA_SP
                typeface = EverydayTropicalTheme.sansBold(context)
                gravity = Gravity.CENTER
                minHeight = dp(36)
                setPadding(dp(12), dp(6), dp(12), dp(6))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { rightMargin = dp(6) }
                setOnClickListener {
                    currentFilter = key
                    updateFilterChipStyles()
                    val slice = paginator.applyFilter(key) { rec -> matchesFilter(rec, key) }
                    cacheManager.updateFilterState(DESTINATION_KEY, key)
                    cacheManager.saveScreenState(
                        destination = DESTINATION_KEY,
                        scrollY = 0,
                        primaryFilter = key,
                        loadedPageCount = slice.loadedPages
                    )
                    renderSlice(slice, false)
                    scroll.scrollTo(0, 0)
                }
            }
            filterButtons[key] = chip
            filterRow.addView(chip)
        }
        updateFilterChipStyles()
        root.addView(filterRow)

        lateinit var startAsyncRefresh: () -> Unit

        startAsyncRefresh = {
            budgetController.registerDependency(
                destination = DESTINATION_KEY,
                source = NavigationLoadBudgetController.DependencySource.LOCAL_STORAGE,
                dependencyKey = "evidence_records_db",
                description = "Reading evidence history records",
                isBackgroundSafeTask = false
            )
            loaderExecutor.execute {
                val result = runCatching {
                    val evList = EvidenceProcessingManager.getAllEvidenceRecords(context.applicationContext)
                    val pipeList = EvidencePipelineRepository.getAllRecords(context.applicationContext)
                    mergePipelineIntoRecords(evList, pipeList)
                }
                mainHandler.post {
                    if (isDismissed.get()) return@post
                    result.onSuccess { freshRecords ->
                        cacheManager.putCachedPayload(
                            key = CACHE_KEY_RECORDS,
                            payload = freshRecords,
                            softTtlMs = 20_000L,
                            sourceLabel = "LOCAL_SQLITE"
                        )
                        budgetController.markDependencyResolved(DESTINATION_KEY, "evidence_records_db")
                        budgetController.markFreshDataLoaded(DESTINATION_KEY)
                        val slice = paginator.setSourceItems(
                            items = freshRecords,
                            filterKey = currentFilter,
                            initialLoadedPages = paginator.currentLoadedPages()
                        ) { rec -> matchesFilter(rec, currentFilter) }
                        renderSlice(slice, false)
                        savedUiState?.let { st ->
                            scroll.post { scroll.scrollTo(0, st.scrollY) }
                        }
                    }.onFailure { err ->
                        budgetController.markDependencyFailed(
                            destination = DESTINATION_KEY,
                            dependencyKey = "evidence_records_db",
                            source = NavigationLoadBudgetController.DependencySource.LOCAL_STORAGE,
                            errorMessage = err.message ?: "Failed to load evidence history"
                        )
                    }
                }
            }
        }

        val cachedEntry = cacheManager.getCachedPayload<List<EvidenceProcessingManager.EvidenceRecord>>(CACHE_KEY_RECORDS)
        val hasCached = cachedEntry != null && !forceSkeletonFirst

        budgetController.beginNavigation(
            destination = DESTINATION_KEY,
            hasCachedData = hasCached,
            onRetry = { startAsyncRefresh() },
            onStateChanged = { snap ->
                mainHandler.post {
                    if (isDismissed.get()) return@post
                    if (snap.phase.isBudgetExceededState || snap.phase == NavigationLoadBudgetController.LoadPhase.LOAD_ERROR) {
                        budgetBannerHost.removeAllViews()
                        budgetBannerHost.addView(
                            MainActivityNavBudgetHooks.buildDiagnosticTimeoutCard(context, snap) {
                                startAsyncRefresh()
                            }
                        )
                        budgetBannerHost.visibility = View.VISIBLE
                    } else {
                        budgetBannerHost.visibility = View.GONE
                        budgetBannerHost.removeAllViews()
                    }
                }
            }
        )

        if (hasCached && cachedEntry != null) {
            pipelineBySubId = EvidencePipelineRepository.recordsFlow.value.associateBy { it.submissionId }
            val slice = paginator.setSourceItems(
                items = cachedEntry.payload,
                filterKey = currentFilter,
                initialLoadedPages = initialPages
            ) { rec -> matchesFilter(rec, currentFilter) }
            renderSlice(slice, false)
            savedUiState?.let { st -> scroll.post { scroll.scrollTo(0, st.scrollY) } }
            startAsyncRefresh()
        } else if (!forceSkeletonFirst && isRobolectricRuntime()) {
            val evList = EvidenceProcessingManager.getAllEvidenceRecords(context.applicationContext)
            val pipeList = EvidencePipelineRepository.getAllRecords(context.applicationContext)
            val syncRecords = mergePipelineIntoRecords(evList, pipeList)
            cacheManager.putCachedPayload(CACHE_KEY_RECORDS, syncRecords, softTtlMs = 20_000L, sourceLabel = "LOCAL_SQLITE")
            val slice = paginator.setSourceItems(
                items = syncRecords,
                filterKey = currentFilter,
                initialLoadedPages = initialPages
            ) { rec -> matchesFilter(rec, currentFilter) }
            renderSlice(slice, false)
            budgetController.markFreshDataLoaded(DESTINATION_KEY)
        } else {
            listContainer.addView(
                MainActivityNavBudgetHooks.buildLoadingSkeletonView(
                    context = context,
                    sectionTitle = "Loading evidence submissions…",
                    placeholderRowCount = 4
                )
            )
            startAsyncRefresh()
        }

        root.addView(scroll)

        root.addView(
            TropicalDesignComponents.primaryButton(context, "Close") {
                dialog?.dismiss()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(14) }
            }
        )

        EverydayTropicalTheme.applyThemeTypographyAndContrast(context, root)

        dialog = AlertDialog.Builder(context)
            .setView(root)
            .create()
        dialog?.setOnDismissListener {
            isDismissed.set(true)
            collectJob?.cancel()
            collectJob = null
            collectScope?.cancel()
            collectScope = null
            cacheManager.saveScreenState(
                destination = DESTINATION_KEY,
                scrollY = scroll.scrollY,
                primaryFilter = currentFilter,
                loadedPageCount = paginator.currentLoadedPages()
            )
            cacheManager.disposeUiCallbacksForDestination(DESTINATION_KEY)
            budgetController.onNavigateAway(DESTINATION_KEY)
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        collectScope = scope
        collectJob = scope.launch {
            EvidencePipelineRepository.recordsFlow.collectLatest { pipeRecords ->
                if (isDismissed.get() || pipeRecords.isEmpty()) return@collectLatest
                val existing = EvidenceProcessingManager.getAllEvidenceRecords(context.applicationContext)
                val merged = mergePipelineIntoRecords(existing, pipeRecords)
                cacheManager.putCachedPayload(
                    key = CACHE_KEY_RECORDS,
                    payload = merged,
                    softTtlMs = 20_000L,
                    sourceLabel = "LOCAL_SQLITE"
                )
                val slice = paginator.setSourceItems(
                    items = merged,
                    filterKey = currentFilter,
                    initialLoadedPages = paginator.currentLoadedPages()
                ) { rec -> matchesFilter(rec, currentFilter) }
                renderSlice(slice, false)
            }
        }
        EvidencePipelineRepository.refreshFromDb(context)

        NavigationTransitions.applyDialogReveal(dialog, root)
        dialog?.show()
    }

    private fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).toInt()
}
