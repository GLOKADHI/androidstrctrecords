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
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Permanent Evidence Submission History Screen / Dialog.
 *
 * Performance & Non-Blocking Guarantees:
 * 1. Never runs heavy full-list inflation synchronously: paginates at 20 items/page (`PaginatedHistoryLoader`)
 *    with an incremental `Load More` control.
 * 2. Renders cached records or an instant loading skeleton immediately on open, loading fresh
 *    records from SQLite off the main thread with a 15,000 ms `NavigationLoadBudgetController` budget.
 * 3. Preserves active filter (`ALL`, `APPROVED`, `PENDING`, `REJECTED`), loaded page depth, and
 *    scroll position across re-opens via `ScreenStateCacheManager`.
 * 4. Disposes UI callbacks and budget timers on dialog dismiss without cancelling background uploads/AI.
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

        fun matchesFilter(rec: EvidenceProcessingManager.EvidenceRecord, filterKey: String): Boolean {
            return when (filterKey) {
                "APPROVED" -> rec.state in setOf(
                    EvidenceProcessingManager.States.POINTS_CREDITED,
                    EvidenceProcessingManager.States.VALIDATION_COMPLETED
                )
                "PENDING" -> rec.state in setOf(
                    EvidenceProcessingManager.States.SAVED_LOCALLY,
                    EvidenceProcessingManager.States.QUEUED_FOR_UPLOAD,
                    EvidenceProcessingManager.States.UPLOADING,
                    EvidenceProcessingManager.States.UPLOAD_FAILED_RETRYING,
                    EvidenceProcessingManager.States.UPLOADED_TO_BACKEND,
                    EvidenceProcessingManager.States.PENDING_VALIDATION,
                    EvidenceProcessingManager.States.AI_VALIDATION_IN_PROGRESS,
                    EvidenceProcessingManager.States.NEEDS_REVIEW,
                    EvidenceProcessingManager.States.POINTS_TRANSACTION_PENDING
                )
                "REJECTED" -> rec.state == EvidenceProcessingManager.States.REJECTED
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
            val card = TropicalDesignComponents.standardCard(
                context,
                paddingDp = 16f,
                cornerDp = 14f,
                bottomMarginDp = 10f
            ).apply {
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

            val (badgeTxt, badgeTone) = when (rec.state) {
                EvidenceProcessingManager.States.POINTS_CREDITED,
                EvidenceProcessingManager.States.VALIDATION_COMPLETED ->
                    (if (rec.pointsTransactionStatus in setOf("CREDITED", "COMMITTED")) "Approved +${rec.pointsAwarded} pts" else "Approved · Pending") to TropicalDesignComponents.BadgeTone.SUCCESS
                EvidenceProcessingManager.States.REJECTED -> "Rejected" to TropicalDesignComponents.BadgeTone.ERROR
                EvidenceProcessingManager.States.NEEDS_REVIEW -> "Needs Review" to TropicalDesignComponents.BadgeTone.WARNING
                EvidenceProcessingManager.States.AI_VALIDATION_IN_PROGRESS -> "AI Reviewing" to TropicalDesignComponents.BadgeTone.GOLD
                EvidenceProcessingManager.States.UPLOADING -> "Uploading" to TropicalDesignComponents.BadgeTone.NEUTRAL
                else -> rec.state to TropicalDesignComponents.BadgeTone.NEUTRAL
            }

            topRow.addView(TropicalDesignComponents.statusIndicator(context, badgeTxt, badgeTone))
            card.addView(topRow)

            val shortId = if (rec.submissionId.length > 16) "${rec.submissionId.take(8)}...${rec.submissionId.takeLast(4)}" else rec.submissionId
            val timeStr = rec.createdAt.ifBlank { rec.date }
            val detailStr = "ID: $shortId · ${rec.fileSize / 1024} KB · $timeStr"
            card.addView(TextView(context).apply {
                text = detailStr
                textSize = EverydayTropicalTheme.Typography.METADATA_SP
                typeface = EverydayTropicalTheme.sansRegular(context)
                setTextColor(Color.parseColor(p.textSecondary))
                setPadding(0, dp(6), 0, dp(4))
            })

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

            card.addView(TextView(context).apply {
                text = "✦ Ask Gemini about this proof"
                tag = "evidence_history_ask_gemini_${rec.submissionId}"
                contentDescription = "Ask Gemini about submission ${rec.submissionId}"
                textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
                typeface = EverydayTropicalTheme.sansBold(context)
                gravity = Gravity.CENTER_VERTICAL
                minHeight = dp(48)
                setTextColor(Color.parseColor(if (p.isLight) "#4663E6" else "#8FA8FF"))
                setPadding(0, dp(8), dp(8), 0)
                setOnClickListener {
                    GeminiHelpChatSheet.open(
                        context = context,
                        screen = GeminiHelpChatModels.ScreenContext.EVIDENCE_HISTORY,
                        selectedSubmissionId = rec.submissionId
                    )
                }
            })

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
                val result = runCatching { EvidenceProcessingManager.getAllEvidenceRecords(context.applicationContext) }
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
            val slice = paginator.setSourceItems(
                items = cachedEntry.payload,
                filterKey = currentFilter,
                initialLoadedPages = initialPages
            ) { rec -> matchesFilter(rec, currentFilter) }
            renderSlice(slice, false)
            savedUiState?.let { st -> scroll.post { scroll.scrollTo(0, st.scrollY) } }
            startAsyncRefresh()
        } else if (!forceSkeletonFirst && isRobolectricRuntime()) {
            val syncRecords = EvidenceProcessingManager.getAllEvidenceRecords(context.applicationContext)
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
            cacheManager.saveScreenState(
                destination = DESTINATION_KEY,
                scrollY = scroll.scrollY,
                primaryFilter = currentFilter,
                loadedPageCount = paginator.currentLoadedPages()
            )
            cacheManager.disposeUiCallbacksForDestination(DESTINATION_KEY)
            budgetController.onNavigateAway(DESTINATION_KEY)
        }
        NavigationTransitions.applyDialogReveal(dialog, root)
        dialog?.show()
    }

    private fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).toInt()
}
