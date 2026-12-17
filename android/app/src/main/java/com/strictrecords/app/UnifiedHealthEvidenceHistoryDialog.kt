@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * Unified Diet & Health Evidence History Modal.
 *
 * Provides one cohesive dark-green evidence browser with category filters:
 * All, Hydration, Mi Fitness, Sweatcoin, Breakfast, Lunch, Dinner, Gym.
 * Displays original evidence thumbnails, validation outcomes, points awarded,
 * full-size image inspection, and quick sync for pending captures.
 */
class UnifiedHealthEvidenceHistoryDialog(
    private val activity: Activity,
    private val db: StrictRecordsLocalDb,
    private val journalData: JSONObject?,
    private val gymData: JSONObject?,
    private val initialFilter: DietHealthDashboardState.EvidenceCategoryFilter = DietHealthDashboardState.EvidenceCategoryFilter.ALL,
    private val onDataChanged: (() -> Unit)? = null
) {

    private enum class EvidenceSectionTab {
        TODAYS_COLLECTION,
        PENDING_UPLOAD_QUEUE
    }

    private var dialog: AlertDialog? = null
    private var activeTab = EvidenceSectionTab.TODAYS_COLLECTION
    private var activeFilter = initialFilter
    private var allItems: List<DietHealthDashboardState.UnifiedEvidenceItem> = emptyList()
    private var capturesByFileName: Map<String, HealthCaptureUploadManager.CaptureItem> = emptyMap()
    private var pendingCaptures: List<HealthCaptureUploadManager.CaptureItem> = emptyList()
    private var pipelineBySubId: Map<String, EvidencePipelineRecord> = emptyMap()
    private var pipelineByFileName: Map<String, EvidencePipelineRecord> = emptyMap()
    private var collectScope: CoroutineScope? = null
    private var collectJob: Job? = null
    private var todayIso: String = HealthEyeCycleManager.localDateIso()

    private val density: Float get() = activity.resources.displayMetrics.density
    private fun dp(v: Int): Int = (v * density).toInt()

    fun show() {
        todayIso = HealthEyeCycleManager.localDateIso()
        allItems = DietHealthDashboardState.collectUnifiedEvidenceItems(activity, db, journalData, gymData)
        val allCaptures = HealthCaptureUploadManager.getAllCaptures(activity)
        capturesByFileName = allCaptures.associateBy { it.file.name }
        pendingCaptures = HealthCaptureUploadManager.getUnsyncedCaptures(activity)
        val allPipeline = EvidencePipelineRepository.getAllRecords(activity)
        pipelineBySubId = allPipeline.associateBy { it.submissionId }
        pipelineByFileName = allPipeline.filter { it.fileName.isNotBlank() }.associateBy { it.fileName }
        val pendingTodayCount = pendingCaptures.count { it.isCapturedOnDate(todayIso) }
        val pendingPrevDaysCount = pendingCaptures.count { !it.isCapturedOnDate(todayIso) }
        val todayCapturedCount = allCaptures.count {
            (it.sourceApp.equals("MI_FITNESS", ignoreCase = true) || it.sourceApp.equals("SWEATCOIN", ignoreCase = true)) &&
                it.isCapturedOnDate(todayIso)
        }

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor(DietHealthDashboardState.BG))
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }

        // Top Header
        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(10))
        }
        val titleCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(styledText("UNIFIED EVIDENCE HISTORY", 10.5f, DietHealthDashboardState.ACCENT_GREEN, bold = true).apply {
            letterSpacing = 0.08f
        })
        val subtitleTv = styledText(
            "${allItems.size} original evidence records",
            15f,
            DietHealthDashboardState.TEXT_PRIMARY,
            bold = true
        )
        titleCol.addView(subtitleTv)
        header.addView(titleCol)

        val btnCloseTop = styledText("✕", 16f, DietHealthDashboardState.TEXT_SECONDARY, bold = true).apply {
            gravity = Gravity.CENTER
            minWidth = dp(48)
            minHeight = dp(48)
            contentDescription = "Close evidence history"
            setOnClickListener { dialog?.dismiss() }
        }
        header.addView(btnCloseTop)
        root.addView(header)

        // Two Clearly Separated Views: "Today's Collection" vs "Pending Upload Queue"
        val tabRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        }
        val tabTodayBtn = styledText(
            "Today's Collection ($todayCapturedCount)",
            11.5f,
            "#030907",
            bold = true
        ).apply {
            gravity = Gravity.CENTER
            minHeight = dp(40)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(6)
            }
        }
        val tabQueueBtn = styledText(
            "Pending Upload Queue (${pendingCaptures.size})",
            11.5f,
            DietHealthDashboardState.TEXT_PRIMARY,
            bold = true
        ).apply {
            gravity = Gravity.CENTER
            minHeight = dp(40)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        tabRow.addView(tabTodayBtn)
        tabRow.addView(tabQueueBtn)
        root.addView(tabRow)

        // Filter Chips Row
        val chipRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val chipScroll = HorizontalScrollView(activity).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
            addView(chipRow)
        }
        root.addView(chipScroll)

        // Local Storage Disclosure + Date-Separated Counters + Prominent Upload Evidence Button
        val storageDir = HealthCaptureUploadManager.getEvidenceStorageDirectory(activity)
        val pendingCount = pendingCaptures.size
        val uploadSnap = HealthCaptureUploadManager.currentProgressSnapshot
        val syncBanner = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = DietHealthDashboardState.cardDrawable(
                density,
                DietHealthDashboardState.CARD_SECONDARY,
                if (pendingCount > 0) DietHealthDashboardState.WARNING else DietHealthDashboardState.BORDER,
                12
            )
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        }
        syncBanner.addView(styledText(
            "Today ($todayIso): Captured today: $todayCapturedCount · Pending upload from today: $pendingTodayCount",
            10.5f,
            DietHealthDashboardState.WATER_BLUE,
            bold = true
        ))
        syncBanner.addView(styledText(
            "Pending upload from previous days: $pendingPrevDaysCount · Never deleted at midnight or re-dated to today.",
            10f,
            if (pendingPrevDaysCount > 0) DietHealthDashboardState.WARNING else DietHealthDashboardState.TEXT_SECONDARY,
            bold = pendingPrevDaysCount > 0
        ).apply { setPadding(0, dp(3), 0, dp(6)) })

        val progressTv = styledText(
            when {
                uploadSnap.isUploading && uploadSnap.totalBytes > 0L ->
                    "Uploading ${uploadSnap.currentFileIndex}/${uploadSnap.totalFiles} · ${uploadSnap.bytesUploaded / 1024L} KB / ${uploadSnap.totalBytes / 1024L} KB"
                uploadSnap.lastReceiptId.isNotBlank() ->
                    "Receipt Acknowledged: ${uploadSnap.lastReceiptId}"
                pendingCount > 0 ->
                    "$pendingCount local health screenshot(s) awaiting backend upload"
                else ->
                    "All captured health screenshots processed"
            },
            11f,
            if (pendingCount > 0) DietHealthDashboardState.WARNING else DietHealthDashboardState.ACCENT_GREEN,
            bold = true
        ).apply { setPadding(0, 0, 0, dp(6)) }
        syncBanner.addView(progressTv)

        val uploadProgressBar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = if (uploadSnap.totalBytes > 0L) {
                ((uploadSnap.bytesUploaded * 100L) / uploadSnap.totalBytes).toInt().coerceIn(0, 100)
            } else if (pendingCount == 0 && capturesByFileName.isNotEmpty()) 100 else 0
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(4)
            ).apply { bottomMargin = dp(8) }
        }
        syncBanner.addView(uploadProgressBar)

        val btnSyncNow = styledText(
            if (pendingCount > 0) "Upload Evidence ($pendingCount Pending)" else "Upload Evidence",
            12f,
            "#030907",
            bold = true
        ).apply {
            gravity = Gravity.CENTER
            minHeight = dp(42)
            background = DietHealthDashboardState.cardDrawable(
                density,
                if (pendingCount > 0) DietHealthDashboardState.ACCENT_GREEN else DietHealthDashboardState.WATER_BLUE,
                if (pendingCount > 0) DietHealthDashboardState.ACCENT_GREEN else DietHealthDashboardState.WATER_BLUE,
                8,
                0
            )
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setOnClickListener {
                if (pendingCount == 0) {
                    Toast.makeText(activity, "All local captures in ${storageDir.name} are already uploaded.", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                isEnabled = false
                text = "Uploading Evidence..."
                val listener: (HealthCaptureUploadManager.UploadProgressSnapshot) -> Unit = { snap ->
                    activity.runOnUiThread {
                        val pct = if (snap.totalBytes > 0L) ((snap.bytesUploaded * 100L) / snap.totalBytes).toInt().coerceIn(0, 100) else 0
                        uploadProgressBar.progress = pct
                        progressTv.text = if (snap.isUploading) {
                            "Uploading ${snap.currentFileIndex}/${snap.totalFiles} (${snap.currentFileName}) · ${snap.bytesUploaded / 1024L} KB / ${snap.totalBytes / 1024L} KB ($pct%)"
                        } else if (snap.lastReceiptId.isNotBlank()) {
                            "Receipt Acknowledged: ${snap.lastReceiptId}"
                        } else {
                            progressTv.text
                        }
                    }
                }
                HealthCaptureUploadManager.addProgressListener(listener)
                HealthCaptureUploadManager.uploadAllPendingCaptures(
                    activity = activity,
                    db = db,
                    onProgress = { cur, tot, _ ->
                        activity.runOnUiThread { text = "Uploading $cur/$tot..." }
                    },
                    onComplete = { _, _, summary ->
                        HealthCaptureUploadManager.removeProgressListener(listener)
                        activity.runOnUiThread {
                            Toast.makeText(activity, summary, Toast.LENGTH_LONG).show()
                            onDataChanged?.invoke()
                            dialog?.dismiss()
                        }
                    }
                )
            }
        }
        syncBanner.addView(btnSyncNow)
        root.addView(syncBanner)

        // Scrollable list container
        val listContainer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }
        val listScroll = ScrollView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(420)
            )
            addView(listContainer)
        }
        root.addView(listScroll)

        fun updateTabVisuals() {
            val isToday = activeTab == EvidenceSectionTab.TODAYS_COLLECTION
            tabTodayBtn.setTextColor(Color.parseColor(if (isToday) "#030907" else DietHealthDashboardState.TEXT_PRIMARY))
            tabTodayBtn.background = DietHealthDashboardState.cardDrawable(
                density,
                if (isToday) DietHealthDashboardState.ACCENT_GREEN else DietHealthDashboardState.CARD_SECONDARY,
                if (isToday) DietHealthDashboardState.ACCENT_GREEN else DietHealthDashboardState.BORDER,
                10
            )
            tabQueueBtn.setTextColor(Color.parseColor(if (!isToday) "#030907" else DietHealthDashboardState.TEXT_PRIMARY))
            tabQueueBtn.background = DietHealthDashboardState.cardDrawable(
                density,
                if (!isToday) DietHealthDashboardState.WARNING else DietHealthDashboardState.CARD_SECONDARY,
                if (!isToday) DietHealthDashboardState.WARNING else DietHealthDashboardState.BORDER,
                10
            )
            chipScroll.visibility = if (isToday) View.VISIBLE else View.GONE
        }

        fun renderFilteredList() {
            updateTabVisuals()
            listContainer.removeAllViews()

            if (activeTab == EvidenceSectionTab.PENDING_UPLOAD_QUEUE) {
                val todayPending = pendingCaptures.filter { it.isCapturedOnDate(todayIso) }
                val prevPending = pendingCaptures.filter { !it.isCapturedOnDate(todayIso) }
                subtitleTv.text = "Pending Upload Queue · ${pendingCaptures.size} awaiting upload"

                if (pendingCaptures.isEmpty()) {
                    val emptyCard = LinearLayout(activity).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.CENTER
                        background = DietHealthDashboardState.cardDrawable(
                            density,
                            DietHealthDashboardState.CARD_PRIMARY,
                            DietHealthDashboardState.BORDER,
                            14
                        )
                        setPadding(dp(20), dp(28), dp(20), dp(28))
                    }
                    emptyCard.addView(styledText(
                        "Pending Upload Queue is empty",
                        13.5f,
                        DietHealthDashboardState.ACCENT_GREEN,
                        bold = true
                    ).apply { gravity = Gravity.CENTER })
                    emptyCard.addView(styledText(
                        "All captured screenshots from today and previous days have been uploaded.",
                        11.5f,
                        DietHealthDashboardState.TEXT_SECONDARY
                    ).apply {
                        gravity = Gravity.CENTER
                        setPadding(0, dp(6), 0, 0)
                    })
                    listContainer.addView(emptyCard)
                    return
                }

                if (todayPending.isNotEmpty()) {
                    listContainer.addView(styledText(
                        "PENDING UPLOAD FROM TODAY ($todayIso) · ${todayPending.size}",
                        10.5f,
                        DietHealthDashboardState.WATER_BLUE,
                        bold = true
                    ).apply { setPadding(0, dp(2), 0, dp(6)) })
                    todayPending.forEach { cap ->
                        listContainer.addView(buildPendingQueueCard(cap, isFromToday = true))
                    }
                }

                if (prevPending.isNotEmpty()) {
                    listContainer.addView(styledText(
                        "PENDING UPLOAD FROM PREVIOUS DAYS · ${prevPending.size}",
                        10.5f,
                        DietHealthDashboardState.WARNING,
                        bold = true
                    ).apply { setPadding(0, dp(8), 0, dp(6)) })
                    prevPending.forEach { cap ->
                        listContainer.addView(buildPendingQueueCard(cap, isFromToday = false))
                    }
                }
                return
            }

            val todayOnlyItems = allItems.filter { it.isFromToday }
            chipRow.removeAllViews()
            DietHealthDashboardState.EvidenceCategoryFilter.values().forEach { filter ->
                val count = if (filter == DietHealthDashboardState.EvidenceCategoryFilter.ALL) {
                    todayOnlyItems.size
                } else {
                    todayOnlyItems.count { it.category == filter }
                }
                val isSelected = filter == activeFilter
                val chip = styledText(
                    "${filter.label} ($count)",
                    11.5f,
                    if (isSelected) "#030907" else DietHealthDashboardState.TEXT_PRIMARY,
                    bold = true
                ).apply {
                    background = DietHealthDashboardState.cardDrawable(
                        density,
                        if (isSelected) DietHealthDashboardState.ACCENT_GREEN else DietHealthDashboardState.CARD_SECONDARY,
                        if (isSelected) DietHealthDashboardState.ACCENT_GREEN else DietHealthDashboardState.BORDER,
                        20
                    )
                    setPadding(dp(12), dp(8), dp(12), dp(8))
                    minHeight = dp(38)
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { rightMargin = dp(8) }
                    setOnClickListener {
                        activeFilter = filter
                        NavigationTransitions.animateContainerChange(root, 200L)
                        renderFilteredList()
                    }
                }
                chipRow.addView(chip)
            }

            val filtered = DietHealthDashboardState.filterEvidenceItems(todayOnlyItems, activeFilter)
            subtitleTv.text = "Today's Collection ($todayIso) · ${filtered.size} ${if (activeFilter == DietHealthDashboardState.EvidenceCategoryFilter.ALL) "record(s)" else "${activeFilter.label.lowercase()} record(s)"}"

            if (filtered.isEmpty()) {
                val emptyCard = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    background = DietHealthDashboardState.cardDrawable(
                        density,
                        DietHealthDashboardState.CARD_PRIMARY,
                        DietHealthDashboardState.BORDER,
                        14
                    )
                    setPadding(dp(20), dp(28), dp(20), dp(28))
                }
                emptyCard.addView(styledText(
                    "No ${activeFilter.label} evidence captured today ($todayIso)",
                    13.5f,
                    DietHealthDashboardState.TEXT_PRIMARY,
                    bold = true
                ).apply { gravity = Gravity.CENTER })
                emptyCard.addView(styledText(
                    if (pendingPrevDaysCount > 0) {
                        "$pendingPrevDaysCount previous-day file(s) are waiting in the Pending Upload Queue tab."
                    } else {
                        "Captured photos, health screenshots, meal views, and workout logs for today appear here automatically."
                    },
                    11.5f,
                    DietHealthDashboardState.TEXT_SECONDARY
                ).apply {
                    gravity = Gravity.CENTER
                    setPadding(0, dp(6), 0, 0)
                })
                NavigationTransitions.animateDetailReveal(emptyCard, baseDurationMs = 200L)
                listContainer.addView(emptyCard)
                return
            }

            filtered.forEachIndexed { idx, item ->
                val card = buildEvidenceCard(item)
                NavigationTransitions.animateDetailReveal(card, staggerIndex = idx, baseDurationMs = 200L)
                listContainer.addView(card)
            }
        }

        tabTodayBtn.setOnClickListener {
            activeTab = EvidenceSectionTab.TODAYS_COLLECTION
            renderFilteredList()
        }
        tabQueueBtn.setOnClickListener {
            activeTab = EvidenceSectionTab.PENDING_UPLOAD_QUEUE
            renderFilteredList()
        }

        renderFilteredList()

        // Footer actions
        val footer = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
        }
        val btnAllSystemHistory = styledText("System Proofs Log", 12f, DietHealthDashboardState.WATER_BLUE, bold = true).apply {
            gravity = Gravity.CENTER
            minHeight = dp(48)
            background = DietHealthDashboardState.cardDrawable(
                density,
                DietHealthDashboardState.CARD_SECONDARY,
                DietHealthDashboardState.WATER_BLUE,
                10
            )
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(8)
            }
            setOnClickListener {
                dialog?.dismiss()
                EvidenceHistoryDialog(activity).show()
            }
        }
        val btnDone = styledText("Close", 12.5f, "#030907", bold = true).apply {
            gravity = Gravity.CENTER
            minHeight = dp(48)
            background = DietHealthDashboardState.cardDrawable(
                density,
                DietHealthDashboardState.ACCENT_GREEN,
                DietHealthDashboardState.ACCENT_GREEN,
                10,
                0
            )
            setPadding(dp(14), dp(10), dp(14), dp(10))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { dialog?.dismiss() }
        }
        footer.addView(btnAllSystemHistory)
        footer.addView(btnDone)
        root.addView(footer)

        dialog = AlertDialog.Builder(activity)
            .setView(root)
            .create()
        dialog?.setOnDismissListener {
            collectJob?.cancel()
            collectJob = null
            collectScope?.cancel()
            collectScope = null
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        collectScope = scope
        collectJob = scope.launch {
            EvidencePipelineRepository.recordsFlow.collectLatest { recs ->
                pipelineBySubId = recs.associateBy { it.submissionId }
                pipelineByFileName = recs.filter { it.fileName.isNotBlank() }.associateBy { it.fileName }
                allItems = DietHealthDashboardState.collectUnifiedEvidenceItems(activity, db, journalData, gymData)
                val freshCaptures = HealthCaptureUploadManager.getAllCaptures(activity)
                capturesByFileName = freshCaptures.associateBy { it.file.name }
                pendingCaptures = HealthCaptureUploadManager.getUnsyncedCaptures(activity)
                renderFilteredList()
            }
        }
        EvidencePipelineRepository.refreshFromDb(activity)
        dialog?.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        NavigationTransitions.applyDialogReveal(dialog, root)
        dialog?.show()
    }

    private fun buildPendingQueueCard(
        cap: HealthCaptureUploadManager.CaptureItem,
        isFromToday: Boolean
    ): View {
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = DietHealthDashboardState.cardDrawable(
                density,
                DietHealthDashboardState.CARD_PRIMARY,
                if (isFromToday) DietHealthDashboardState.WATER_BLUE else DietHealthDashboardState.WARNING,
                14
            )
            setPadding(dp(12), dp(12), dp(12), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        }

        val sourceLabel = if (cap.sourceApp.equals("SWEATCOIN", ignoreCase = true)) "SWEATCOIN" else "MI FITNESS"
        val topRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topRow.addView(styledText(sourceLabel, 9.5f, DietHealthDashboardState.WATER_BLUE, bold = true).apply {
            background = DietHealthDashboardState.cardDrawable(
                density,
                DietHealthDashboardState.WATER_BLUE_SOFT,
                DietHealthDashboardState.WATER_BLUE,
                6
            )
            setPadding(dp(6), dp(2), dp(6), dp(2))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = dp(8) }
        })

        val dateBadgeText = if (cap.isDateReconciliationRequired) {
            HealthEyeCycleManager.DATE_RECONCILIATION_REQUIRED
        } else {
            "Captured: ${cap.captureDateDisplay}"
        }
        topRow.addView(styledText(
            dateBadgeText,
            10.5f,
            if (cap.isDateReconciliationRequired || !isFromToday) DietHealthDashboardState.WARNING else DietHealthDashboardState.TEXT_SECONDARY,
            bold = cap.isDateReconciliationRequired || !isFromToday
        ).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })

        topRow.addView(styledText(cap.lifecycleState.name, 9.5f, DietHealthDashboardState.WARNING, bold = true).apply {
            background = DietHealthDashboardState.cardDrawable(
                density,
                DietHealthDashboardState.CARD_SECONDARY,
                DietHealthDashboardState.WARNING,
                6
            )
            setPadding(dp(7), dp(3), dp(7), dp(3))
        })
        card.addView(topRow)

        val sectionName = cap.category?.replace("_", " ") ?: "Dashboard Screenshot"
        card.addView(styledText("$sourceLabel · $sectionName", 12.5f, DietHealthDashboardState.TEXT_PRIMARY, bold = true).apply {
            setPadding(0, dp(6), 0, dp(2))
        })
        card.addView(styledText(
            "${cap.file.name} · ${cap.sizeKb} KB · ${cap.displayDate}",
            10f,
            DietHealthDashboardState.TEXT_SECONDARY
        ))

        val actionRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        val btnPreview = styledText("Preview", 11f, DietHealthDashboardState.WATER_BLUE, bold = true).apply {
            gravity = Gravity.CENTER
            minHeight = dp(38)
            background = DietHealthDashboardState.cardDrawable(
                density,
                DietHealthDashboardState.CARD_SECONDARY,
                DietHealthDashboardState.WATER_BLUE,
                8
            )
            setPadding(dp(12), dp(6), dp(12), dp(6))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(8)
            }
            setOnClickListener {
                showPhotoPreviewDialog("$sourceLabel · ${cap.captureDateDisplay}", cap.file.absolutePath)
            }
        }
        val btnRetry = styledText("Retry Upload", 11f, "#030907", bold = true).apply {
            gravity = Gravity.CENTER
            minHeight = dp(38)
            background = DietHealthDashboardState.cardDrawable(
                density,
                DietHealthDashboardState.ACCENT_GREEN,
                DietHealthDashboardState.ACCENT_GREEN,
                8,
                0
            )
            setPadding(dp(12), dp(6), dp(12), dp(6))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                isEnabled = false
                text = "Retrying…"
                val cat = cap.category ?: "DAILY_OVERVIEW"
                HealthCaptureUploadManager.uploadSingleCapture(
                    context = activity,
                    db = db,
                    item = cap,
                    targetApp = cap.sourceApp,
                    category = cat
                ) { ok, err ->
                    activity.runOnUiThread {
                        if (ok) {
                            Toast.makeText(
                                activity,
                                "Uploaded $sourceLabel (${cap.captureDateDisplay})",
                                Toast.LENGTH_SHORT
                            ).show()
                            onDataChanged?.invoke()
                            dialog?.dismiss()
                        } else {
                            isEnabled = true
                            text = "Retry Upload"
                            Toast.makeText(
                                activity,
                                err ?: "Retry failed; file kept in queue.",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                }
            }
        }
        actionRow.addView(btnPreview)
        actionRow.addView(btnRetry)
        card.addView(actionRow)
        return card
    }

    private fun buildEvidenceCard(item: DietHealthDashboardState.UnifiedEvidenceItem): View {
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = DietHealthDashboardState.cardDrawable(
                density,
                DietHealthDashboardState.CARD_PRIMARY,
                DietHealthDashboardState.BORDER,
                14
            )
            setPadding(dp(12), dp(12), dp(12), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        }

        val topRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val catBadge = styledText(item.category.label.uppercase(), 9.5f, DietHealthDashboardState.WATER_BLUE, bold = true).apply {
            background = DietHealthDashboardState.cardDrawable(
                density,
                DietHealthDashboardState.WATER_BLUE_SOFT,
                DietHealthDashboardState.WATER_BLUE,
                6
            )
            setPadding(dp(6), dp(2), dp(6), dp(2))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = dp(8) }
        }
        topRow.addView(catBadge)

        topRow.addView(styledText(item.timestampDisplay, 10.5f, DietHealthDashboardState.TEXT_SECONDARY).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })

        val linkedCapture = item.captureFileName?.let { capturesByFileName[it] }
        val linkedPipeline = item.evidenceSubmissionId?.let { pipelineBySubId[it] }
            ?: item.captureFileName?.let { pipelineByFileName[it] }
        val pipeErr = linkedPipeline?.let { UploadDiagnosticsPanelView.sanitizeDiagnosticError(it.lastError) }.orEmpty()
        val hasPipeErr = linkedPipeline != null && (linkedPipeline.retryRequired || linkedPipeline.failureKind != UploadFailureKind.NONE)
        val resolvedStatusText = when {
            hasPipeErr -> "Retry Required · Stage ${linkedPipeline!!.currentStage.stepNumber}/7"
            linkedPipeline != null && linkedPipeline.hasActiveWork ->
                "Stage ${linkedPipeline.currentStage.stepNumber}/7 · ${linkedPipeline.currentStage.displayName}"
            linkedPipeline?.transport?.syncFidelity == FirestoreInlineEvidenceCodec.SYNC_FIDELITY_PREVIEW ->
                "Preview Synced"
            linkedCapture != null -> linkedCapture.lifecycleState.name
            else -> item.statusLabel
        }
        val resolvedStatusColor = when {
            hasPipeErr -> DietHealthDashboardState.ERROR
            linkedPipeline != null && linkedPipeline.hasActiveWork -> DietHealthDashboardState.WATER_BLUE
            linkedPipeline?.transport?.syncFidelity == FirestoreInlineEvidenceCodec.SYNC_FIDELITY_PREVIEW ->
                DietHealthDashboardState.WARNING
            linkedCapture != null -> when (linkedCapture.lifecycleState) {
                HealthCaptureUploadManager.EvidenceLifecycleState.SYNCHRONIZED -> DietHealthDashboardState.ACCENT_GREEN
                HealthCaptureUploadManager.EvidenceLifecycleState.ANALYZED -> DietHealthDashboardState.ACCENT_GREEN
                HealthCaptureUploadManager.EvidenceLifecycleState.UPLOADED -> DietHealthDashboardState.WATER_BLUE
                HealthCaptureUploadManager.EvidenceLifecycleState.CAPTURED -> DietHealthDashboardState.WARNING
            }
            else -> item.statusColorHex
        }

        val statusBadge = styledText(resolvedStatusText, 10f, resolvedStatusColor, bold = true).apply {
            background = DietHealthDashboardState.cardDrawable(
                density,
                DietHealthDashboardState.CARD_SECONDARY,
                resolvedStatusColor,
                6
            )
            setPadding(dp(7), dp(3), dp(7), dp(3))
        }
        topRow.addView(statusBadge)
        card.addView(topRow)

        val bodyRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }

        // Thumbnails (up to 2 side-by-side for Before/After or Meal multi-view)
        val thumbPaths = listOfNotNull(item.primaryPhotoPath, item.secondaryPhotoPath)
        if (thumbPaths.isNotEmpty()) {
            val thumbWrap = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { rightMargin = dp(10) }
            }
            thumbPaths.forEach { path ->
                val bmp = decodeThumb(File(path), 140)
                if (bmp != null) {
                    val iv = ImageView(activity).apply {
                        setImageBitmap(bmp)
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        contentDescription = "Evidence thumbnail for ${item.title}"
                        background = DietHealthDashboardState.cardDrawable(
                            density,
                            DietHealthDashboardState.CARD_SECONDARY,
                            DietHealthDashboardState.BORDER,
                            8
                        )
                        clipToOutline = true
                        layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)).apply {
                            rightMargin = dp(4)
                        }
                        setOnClickListener { showPhotoPreviewDialog(item.title, path) }
                    }
                    thumbWrap.addView(iv)
                }
            }
            if (thumbWrap.childCount > 0) bodyRow.addView(thumbWrap)
        }

        val infoCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        infoCol.addView(styledText(item.title, 13f, DietHealthDashboardState.TEXT_PRIMARY, bold = true))
        infoCol.addView(styledText(item.subtitle, 11f, DietHealthDashboardState.TEXT_SECONDARY).apply {
            maxLines = 2
            setPadding(0, dp(2), 0, 0)
        })
        if (!item.pointsText.isNullOrBlank()) {
            infoCol.addView(styledText(item.pointsText, 11f, DietHealthDashboardState.ACCENT_GREEN, bold = true).apply {
                setPadding(0, dp(3), 0, 0)
            })
        }
        bodyRow.addView(infoCol)
        card.addView(bodyRow)

        if (linkedPipeline != null) {
            val pipeMeta = buildString {
                append("Pipeline: Stage ${linkedPipeline.currentStage.stepNumber}/7 (${linkedPipeline.currentStage.displayName})")
                append(if (linkedPipeline.isReceiptConfirmed) " · Receipt Confirmed" else " · Receipt Pending")
                if (linkedPipeline.transport.syncFidelity == FirestoreInlineEvidenceCodec.SYNC_FIDELITY_PREVIEW) {
                    append("\nPreview Synced (Original Retained Locally)")
                }
                if (pipeErr.isNotBlank()) append("\n$pipeErr")
            }
            card.addView(styledText(pipeMeta, 10f, if (hasPipeErr) DietHealthDashboardState.ERROR else DietHealthDashboardState.WATER_BLUE, bold = hasPipeErr).apply {
                setPadding(0, dp(4), 0, dp(2))
            })
        }

        if (linkedCapture != null) {
            val pathText = buildString {
                append("Path: ${linkedCapture.file.absolutePath}")
                if (linkedCapture.sha256.isNotBlank()) append("\nSHA-256: ${linkedCapture.sha256.take(16)}…")
                if (linkedCapture.backendReceiptId.isNotBlank()) append(" · Receipt: ${linkedCapture.backendReceiptId}")
            }
            card.addView(styledText(pathText, 9.5f, DietHealthDashboardState.TEXT_SECONDARY).apply {
                setPadding(0, dp(6), 0, dp(4))
            })

            val lifecycleRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(4) }
            }
            val currentIdx = linkedCapture.lifecycleState.ordinal
            HealthCaptureUploadManager.EvidenceLifecycleState.values().forEachIndexed { idx, st ->
                val reached = idx <= currentIdx
                val badgeColor = if (reached) {
                    if (st == HealthCaptureUploadManager.EvidenceLifecycleState.CAPTURED) DietHealthDashboardState.WATER_BLUE
                    else DietHealthDashboardState.ACCENT_GREEN
                } else DietHealthDashboardState.TEXT_SECONDARY
                lifecycleRow.addView(
                    styledText(st.name, 8.5f, badgeColor, bold = reached).apply {
                        gravity = Gravity.CENTER
                        background = DietHealthDashboardState.cardDrawable(
                            density,
                            DietHealthDashboardState.CARD_SECONDARY,
                            if (reached) badgeColor else DietHealthDashboardState.BORDER_SUBTLE,
                            5
                        )
                        setPadding(dp(4), dp(2), dp(4), dp(2))
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                            if (idx < 3) rightMargin = dp(4)
                        }
                    }
                )
            }
            card.addView(lifecycleRow)
        }

        card.addView(styledText("✦ Ask Gemini about this proof", 11.5f, "#8FA8FF", bold = true).apply {
            tag = "unified_evidence_ask_gemini_${item.id}"
            contentDescription = "Ask Gemini about ${item.title}"
            gravity = Gravity.CENTER_VERTICAL
            minHeight = dp(44)
            setPadding(0, dp(6), dp(8), 0)
            setOnClickListener {
                GeminiHelpChatSheet.open(
                    context = activity,
                    screen = if (item.evidenceSubmissionId != null) {
                        GeminiHelpChatModels.ScreenContext.EVIDENCE_HISTORY
                    } else {
                        GeminiHelpChatModels.ScreenContext.DIET_HEALTH
                    },
                    selectedSubmissionId = item.evidenceSubmissionId
                )
            }
        })

        card.setOnClickListener {
            when {
                !item.captureFileName.isNullOrBlank() -> {
                    FloatingHealthAssistantController.reviewSavedCapture(activity, db, item.captureFileName)
                }
                !item.evidenceSubmissionId.isNullOrBlank() -> {
                    EvidenceProcessingTrackerDialog(activity, item.evidenceSubmissionId).show()
                }
                !item.primaryPhotoPath.isNullOrBlank() -> {
                    showPhotoPreviewDialog(item.title, item.primaryPhotoPath)
                }
            }
        }
        return card
    }

    private fun showPhotoPreviewDialog(title: String, path: String) {
        val file = File(path)
        val bmp = decodeThumb(file, 900)
        if (bmp == null) {
            Toast.makeText(activity, "Original image file is not available locally.", Toast.LENGTH_SHORT).show()
            return
        }
        val wrap = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor(DietHealthDashboardState.BG))
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        wrap.addView(styledText(title, 13.5f, DietHealthDashboardState.TEXT_PRIMARY, bold = true).apply {
            setPadding(0, 0, 0, dp(10))
        })
        wrap.addView(ImageView(activity).apply {
            setImageBitmap(bmp)
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = title
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(360)
            )
        })
        val previewDlg = AlertDialog.Builder(activity)
            .setView(wrap)
            .setPositiveButton("Close", null)
            .create()
        NavigationTransitions.applyDialogReveal(previewDlg, wrap)
        previewDlg.show()
    }

    private fun decodeThumb(file: File, targetSize: Int): Bitmap? {
        if (!file.exists() || file.length() == 0L) return null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= targetSize && bounds.outHeight / (sample * 2) >= targetSize) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            BitmapFactory.decodeFile(file.absolutePath, opts)
        } catch (_: Throwable) {
            null
        }
    }

    private fun styledText(text: String, sizeSp: Float, colorHex: String, bold: Boolean = false): TextView {
        return TextView(activity).apply {
            this.text = text
            textSize = sizeSp
            setTextColor(Color.parseColor(colorHex))
            tag = DietHealthDashboardState.PRESERVE_COLOR_TAG
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }
    }
}
