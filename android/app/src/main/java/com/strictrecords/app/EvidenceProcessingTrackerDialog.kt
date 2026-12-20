@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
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

/**
 * Live Evidence Processing & 7-Stage Pipeline Tracker Dialog (R3, R5, R6).
 *
 * Observes [EvidencePipelineRepository.recordsFlow] live while open (with guaranteed
 * cleanup in [AlertDialog.setOnDismissListener]) and hosts [ImageUploadProgressPanel]
 * with:
 * - Determinate byte transfer progress (Cloud Storage/Proxy) vs indeterminate Firestore atomic write states
 * - `syncFidelity` badge (`ORIGINAL_EVIDENCE_SYNCED` vs `INLINE_PREVIEW_SYNCED`)
 * - All 7 `PipelineStage` rows with per-stage timestamps, retry info, and sanitized errors
 * - Expandable [UploadDiagnosticsPanelView]
 * - Non-destructive "Continue in Background" so active submissions are never cancelled/lost.
 */
class EvidenceProcessingTrackerDialog(
    private val context: Context,
    private val submissionId: String
) {

    private val handler = Handler(Looper.getMainLooper())
    private var dialog: AlertDialog? = null
    private var collectScope: CoroutineScope? = null
    private var collectJob: Job? = null

    private lateinit var progressPanel: ImageUploadProgressPanel
    private val verdictContainer = LinearLayout(context)
    private val btnClose = Button(context)

    private var trackedBatchId: String = submissionId

    private val queueListener: (PersistentUploadQueueManager.QueuedUploadRecord) -> Unit = { record ->
        if (record.submissionId == submissionId ||
            (trackedBatchId.isNotBlank() && record.batchId == trackedBatchId)
        ) {
            handler.post { refreshFromStores() }
        }
    }

    private val recordListener: (EvidenceProcessingManager.EvidenceRecord) -> Unit = { record ->
        if (record.submissionId == submissionId ||
            (trackedBatchId.isNotBlank() && record.batchId == trackedBatchId)
        ) {
            handler.post { refreshFromStores() }
        }
    }

    private val progressListener: (EvidenceProcessingManager.ProgressEvent) -> Unit = { evt ->
        if (evt.submissionId == submissionId ||
            PersistentUploadQueueManager.getBatchRecords(context, trackedBatchId).any { it.submissionId == evt.submissionId }
        ) {
            handler.post { refreshFromStores() }
        }
    }

    fun show() {
        val p = EverydayTropicalTheme.palette(context)
        val seedRec = PersistentUploadQueueManager.getSubmissionRecord(context, submissionId)
        if (seedRec != null && seedRec.batchId.isNotBlank()) {
            trackedBatchId = seedRec.batchId
        }

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor(p.bg))
            val pad = dp(18)
            setPadding(pad, pad, pad, pad)
        }

        // Header
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(14))
        }
        val titleCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(8)
            }
        }
        titleCol.addView(TextView(context).apply {
            text = "Evidence Upload & 7-Stage Tracker"
            textSize = EverydayTropicalTheme.Typography.METADATA_SP
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(p.green))
        })
        val shortId = if (submissionId.length > 16) "${submissionId.take(8)}...${submissionId.takeLast(4)}" else submissionId
        titleCol.addView(TextView(context).apply {
            text = "Submission $shortId"
            textSize = EverydayTropicalTheme.Typography.CARD_TITLE_SP
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(p.textPrimary))
        })
        header.addView(titleCol)

        header.addView(TropicalDesignComponents.statusIndicator(context, "Persistent", TropicalDesignComponents.BadgeTone.SUCCESS))
        root.addView(header)

        // Verdict Container (Approved / Rejected / Manual Review Banner)
        verdictContainer.apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(12)
            }
        }
        root.addView(verdictContainer)

        // Rectangular 7-Stage Pipeline + Transport Progress + Diagnostics Panel
        progressPanel = ImageUploadProgressPanel(
            context = context,
            onRetryImage = { targetSubId ->
                EvidencePipelineRepository.manualRetry(context, targetSubId)
                refreshFromStores()
            },
            onRetryBatch = { batchId ->
                PersistentUploadQueueManager.retryFailedImagesInBatch(context, batchId)
                refreshFromStores()
            }
        ).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(14)
            }
        }
        root.addView(progressPanel)

        // Loading indicator row (shown during upload/retry/clear operations)
        val loadingRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = TropicalDesignComponents.cardDrawable(context, fillHex = p.surface, strokeHex = p.border, cornerDp = 10f, strokeWidthDp = 1f)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(10)
            }
        }
        val loadingSpinner = android.widget.ProgressBar(context).apply {
            isIndeterminate = true
            layoutParams = LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(10) }
        }
        val loadingText = TextView(context).apply {
            text = "Processing evidence..."
            textSize = EverydayTropicalTheme.Typography.BODY_SP
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(p.textPrimary))
        }
        loadingRow.addView(loadingSpinner)
        loadingRow.addView(loadingText)
        root.addView(loadingRow)

        // Proof switcher for all pending/active proofs in the queue
        val pendingProofs = EvidencePipelineRepository.recordsFlow.value.filter { it.queueState !in PersistentUploadQueueManager.States.ALL_TERMINAL_STATES }
        if (pendingProofs.size > 1) {
            val switcherScroll = android.widget.HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(10)
                }
            }
            val switcherRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            pendingProofs.forEachIndexed { idx, rec ->
                val isCurrent = rec.submissionId == submissionId
                val chip = TextView(context).apply {
                    text = "${idx + 1}. ${rec.fileName.take(14)}"
                    textSize = 11f
                    typeface = EverydayTropicalTheme.sansBold(context)
                    setTextColor(Color.parseColor(if (isCurrent) p.onAccent else p.textPrimary))
                    background = TropicalDesignComponents.cardDrawable(
                        context,
                        fillHex = if (isCurrent) p.green else p.surface,
                        strokeHex = if (isCurrent) p.green else p.border,
                        cornerDp = 16f,
                        strokeWidthDp = 1f
                    )
                    setPadding(dp(10), dp(6), dp(10), dp(6))
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        marginEnd = dp(6)
                    }
                    setOnClickListener {
                        if (!isCurrent) {
                            dialog?.dismiss()
                            EvidenceProcessingTrackerDialog(context, rec.submissionId).show()
                        }
                    }
                }
                switcherRow.addView(chip)
            }
            switcherScroll.addView(switcherRow)
            root.addView(switcherScroll)
        }

        // Clear Evidence action (removes stuck/pending evidence from local queue)
        val btnClearEvidence = TextView(context).apply {
            text = "Clear Evidence"
            tag = "tracker_clear_evidence_btn"
            contentDescription = "Clear evidence files in submission"
            textSize = EverydayTropicalTheme.Typography.BODY_SP
            typeface = EverydayTropicalTheme.sansBold(context)
            gravity = Gravity.CENTER
            minimumHeight = dp(48)
            setTextColor(Color.WHITE)
            background = TropicalDesignComponents.cardDrawable(
                context,
                fillHex = p.error,
                strokeHex = p.error,
                cornerDp = 12f,
                strokeWidthDp = 0f
            )
            setPadding(dp(16), dp(12), dp(16), dp(12))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8)
            }
            setOnClickListener {
                val appCtx = context.applicationContext
                val subId = submissionId
                loadingText.text = "Clearing evidence..."
                loadingRow.visibility = View.VISIBLE
                Thread {
                    runCatching {
                        val db = StrictRecordsLocalDb.getInstance(appCtx)
                        db.writableDatabase.delete(PersistentUploadQueueManager.TABLE_NAME, "submission_id = ?", arrayOf(subId))
                        db.writableDatabase.delete(EvidenceProcessingManager.TABLE_STAGES, "submission_id = ?", arrayOf(subId))
                        db.writableDatabase.delete(EvidenceProcessingManager.TABLE_NAME, "submission_id = ?", arrayOf(subId))
                        androidx.work.WorkManager.getInstance(appCtx).cancelUniqueWork("sr_ev_$subId")
                        EvidencePipelineRepository.refreshFromDb(appCtx)
                    }
                    root.post {
                        android.widget.Toast.makeText(context, "Evidence cleared from submission.", android.widget.Toast.LENGTH_SHORT).show()
                        dialog?.dismiss()
                    }
                }.start()
            }
        }
        root.addView(btnClearEvidence)

        run {
            val btnClearAll = TextView(context).apply {
                text = "Clear All Pending Proofs"
                textSize = EverydayTropicalTheme.Typography.BODY_SP
                typeface = EverydayTropicalTheme.sansBold(context)
                gravity = Gravity.CENTER
                minimumHeight = dp(44)
                setTextColor(Color.parseColor(p.error))
                background = TropicalDesignComponents.cardDrawable(
                    context,
                    fillHex = p.surface,
                    strokeHex = p.error,
                    cornerDp = 10f,
                    strokeWidthDp = 1f
                )
                setPadding(dp(12), dp(8), dp(12), dp(8))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(10)
                }
                setOnClickListener {
                    val appCtx = context.applicationContext
                    loadingText.text = "Clearing all pending proofs..."
                    loadingRow.visibility = View.VISIBLE
                    Thread {
                        var count = 0
                        runCatching {
                            val db = StrictRecordsLocalDb.getInstance(appCtx)
                            val wm = androidx.work.WorkManager.getInstance(appCtx)
                            runCatching { wm.cancelAllWorkByTag("evidence_upload") }
                            val filePaths = mutableListOf<String>()
                            db.readableDatabase.rawQuery(
                                "SELECT evidence_file_reference FROM ${PersistentUploadQueueManager.TABLE_NAME} WHERE state NOT IN ('COMPLETED','SYNCED','APPROVED','POINTS_CREDITED')",
                                null
                            ).use { c ->
                                while (c.moveToNext()) {
                                    val p = c.getString(0).orEmpty()
                                    if (p.isNotBlank()) filePaths.add(p)
                                }
                            }
                            filePaths.forEach { path ->
                                runCatching {
                                    val f = java.io.File(path)
                                    if (f.exists()) f.delete()
                                    val jsonSidecar = java.io.File(f.parentFile, "${f.nameWithoutExtension}.json")
                                    if (jsonSidecar.exists()) jsonSidecar.delete()
                                }
                            }
                            val wdb = db.writableDatabase
                            wdb.beginTransaction()
                            try {
                                count = wdb.delete(
                                    PersistentUploadQueueManager.TABLE_NAME,
                                    "state NOT IN ('COMPLETED','SYNCED','APPROVED','POINTS_CREDITED')",
                                    null
                                )
                                wdb.delete(
                                    EvidenceProcessingManager.TABLE_STAGES,
                                    "submission_id NOT IN (SELECT submission_id FROM ${PersistentUploadQueueManager.TABLE_NAME})",
                                    null
                                )
                                wdb.setTransactionSuccessful()
                            } finally {
                                wdb.endTransaction()
                            }
                            EvidencePipelineRepository.refreshFromDb(appCtx)
                        }
                        root.post {
                            android.widget.Toast.makeText(context, "Cleared $count pending proofs.", android.widget.Toast.LENGTH_SHORT).show()
                            dialog?.dismiss()
                        }
                    }.start()
                }
            }
            root.addView(btnClearAll)
        }

        // Bottom Action — never cancels or discards an active background submission
        btnClose.apply {
            text = "Continue in Background"
            isAllCaps = false
            textSize = EverydayTropicalTheme.Typography.BODY_SP
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(p.onAccent))
            background = TropicalDesignComponents.cardDrawable(context, fillHex = p.green, strokeHex = p.green, cornerDp = 12f, strokeWidthDp = 0f)
            minimumHeight = dp(48)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            setOnClickListener { dialog?.dismiss() }
        }
        root.addView(btnClose)

        EverydayTropicalTheme.applyThemeTypographyAndContrast(context, root)

        val scrollView = ScrollView(context).apply {
            isFillViewport = true
            addView(root)
        }

        dialog = AlertDialog.Builder(context)
            .setView(scrollView)
            .create()

        dialog?.setOnDismissListener {
            PersistentUploadQueueManager.removeListener(queueListener)
            EvidenceProcessingManager.removeListener(recordListener)
            EvidenceProcessingManager.removeProgressListener(progressListener)
            collectJob?.cancel()
            collectJob = null
            collectScope?.cancel()
            collectScope = null
        }

        PersistentUploadQueueManager.addListener(queueListener)
        EvidenceProcessingManager.addListener(recordListener)
        EvidenceProcessingManager.addProgressListener(progressListener)

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        collectScope = scope
        collectJob = scope.launch {
            EvidencePipelineRepository.recordsFlow.collectLatest { allRecords ->
                val relevant = allRecords.filter {
                    it.submissionId == submissionId ||
                        (trackedBatchId.isNotBlank() && it.batchId == trackedBatchId)
                }
                if (relevant.isNotEmpty()) {
                    refreshFromStores(relevant)
                }
            }
        }

        EvidencePipelineRepository.refreshFromDb(context)
        refreshFromStores()
        dialog?.show()
    }

    private fun refreshFromStores(preloadedRecords: List<EvidencePipelineRecord>? = null) {
        val pipelineRecords = preloadedRecords ?: EvidencePipelineRepository.getAllRecords(context).filter {
            it.submissionId == submissionId || (trackedBatchId.isNotBlank() && it.batchId == trackedBatchId)
        }
        val snapshot = PersistentUploadQueueManager.getBatchSnapshot(context, trackedBatchId)
            ?: PersistentUploadQueueManager.getBatchSnapshot(context, submissionId)
        if (snapshot != null) {
            trackedBatchId = snapshot.batchId
            progressPanel.render(snapshot, pipelineRecords)
            renderVerdictIfReady(snapshot, pipelineRecords.firstOrNull())
            btnClose.text = if (snapshot.hasActiveWork) "Continue in Background" else "Done"
            return
        }

        // Fallback if only an EvidenceRecord exists
        val ev = EvidenceProcessingManager.getEvidenceRecord(context, submissionId) ?: return
        val fallbackQueue = PersistentUploadQueueManager.QueuedUploadRecord(
            submissionId = ev.submissionId,
            sessionId = ev.sessionId,
            activityId = ev.activityId,
            taskType = ev.taskType,
            date = ev.date,
            category = ev.category,
            description = ev.description,
            evidenceFileReference = ev.evidenceFileReference,
            fileName = ev.fileName,
            fileSize = ev.fileSize,
            mimeType = ev.mimeType,
            sha256Checksum = ev.sha256Checksum,
            createdAt = ev.createdAt,
            uploadOffset = ev.uploadOffset,
            retryCount = ev.retryCount,
            lastUploadError = ev.lastUploadError,
            state = ev.state,
            serverAcknowledgement = ev.serverAcknowledgement,
            aiValidationStatus = ev.aiValidationStatus,
            pointsTransactionStatus = ev.pointsTransactionStatus,
            pointsAwarded = ev.pointsAwarded,
            batchId = ev.batchId,
            evidenceId = ev.evidenceId,
            imageIndex = ev.imageIndex,
            totalImages = ev.totalImages,
            lastProgressAtMs = ev.lastProgressAtMs,
            analysisStage = ev.analysisStage
        )
        val fallbackSnap = ImageUploadTelemetry.buildBatchSnapshot(
            records = listOf(fallbackQueue),
            evidenceRecordsById = mapOf(ev.submissionId to ev),
            isNetworkAvailable = HardwareDeviceVerifier.isNetworkOrWifiAvailable(context)
        ) ?: return
        progressPanel.render(fallbackSnap, pipelineRecords)
        renderVerdictIfReady(fallbackSnap, pipelineRecords.firstOrNull())
        btnClose.text = if (fallbackSnap.hasActiveWork) "Continue in Background" else "Done"
    }

    private fun renderVerdictIfReady(
        snapshot: BatchUploadProgressSnapshot,
        primaryRecord: EvidencePipelineRecord?
    ) {
        val p = EverydayTropicalTheme.palette(context)
        val showVerdict = snapshot.verdictState in setOf(
            PersistentUploadQueueManager.States.APPROVED,
            PersistentUploadQueueManager.States.COMPLETED,
            PersistentUploadQueueManager.States.REJECTED,
            PersistentUploadQueueManager.States.MANUAL_REVIEW,
            EvidenceProcessingManager.States.POINTS_CREDITED
        )
        if (!showVerdict) {
            verdictContainer.visibility = View.GONE
            return
        }

        verdictContainer.visibility = View.VISIBLE
        verdictContainer.removeAllViews()

        val isAppr = snapshot.verdictState in setOf(
            PersistentUploadQueueManager.States.APPROVED,
            PersistentUploadQueueManager.States.COMPLETED,
            EvidenceProcessingManager.States.POINTS_CREDITED
        )
        val isRej = snapshot.verdictState == PersistentUploadQueueManager.States.REJECTED

        val vBg = if (isAppr) p.greenSoft else if (isRej) p.errorSoft else p.amberSoft
        val vStroke = if (isAppr) p.green else if (isRej) p.error else p.amber
        val txUpper = snapshot.pointsTransactionStatus.uppercase()
        val vTitle = when {
            isAppr && txUpper in setOf("CREDITED", "COMMITTED") ->
                "Proof Approved · +${snapshot.pointsAwarded} pts"
            isAppr -> "AI Approved · Points Ledger Processing"
            isRej -> "Proof Rejected (0 pts)"
            else -> "Needs Manual Review"
        }

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = TropicalDesignComponents.cardDrawable(context, fillHex = vBg, strokeHex = vStroke, cornerDp = 12f)
            val pad = dp(14)
            setPadding(pad, pad, pad, pad)
        }
        card.addView(TextView(context).apply {
            text = vTitle
            textSize = EverydayTropicalTheme.Typography.CARD_TITLE_SP
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(vStroke))
        })
        val details = StringBuilder()
        if (snapshot.aiProvider.isNotBlank()) details.append("Validator: ${snapshot.aiProvider}\n")
        val firstScore = snapshot.items.firstOrNull { it.aiScore != null }?.aiScore
        if (firstScore != null) details.append("AI Score: $firstScore\n")
        if (snapshot.aiReason.isNotBlank()) details.append("Reason: ${snapshot.aiReason}\n")
        if (primaryRecord?.aiJob != null) {
            details.append("AI Job: ${primaryRecord.aiJob.jobId} (${primaryRecord.aiJob.processingState})\n")
        }
        if (snapshot.pointsTransactionStatus.isNotBlank()) details.append("Points Ledger: ${snapshot.pointsTransactionStatus}")

        card.addView(TextView(context).apply {
            text = details.toString().trim()
            textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(p.textPrimary))
            setLineSpacing(dp(2).toFloat(), 1f)
            setPadding(0, dp(6), 0, 0)
        })
        verdictContainer.addView(card)
    }

    private fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).toInt()
}
