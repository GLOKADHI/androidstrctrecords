@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.Activity
import android.app.DatePickerDialog
import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executors

/**
 * Botanical-green Daily Summary Dashboard renderer with lazy ListView ViewHolder recycling,
 * immutable historical snapshot support, and expandable timeline/analytics sections.
 */
object DailySummaryDashboardUi {

    private val bgExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    private sealed class FeedRow {
        data class Banner(val title: String, val message: String, val accentHex: String) : FeedRow()
        data class Hero(val hero: DailySummaryMapper.ProductivityHero, val expandedTech: Boolean) : FeedRow()
        data class KpiGrid(val kpi: DailySummaryMapper.KpiSummary) : FeedRow()
        data class Categories(
            val totalCompleted: Int,
            val totalScheduled: Int,
            val items: List<DailySummaryMapper.StudyCategoryMetric>
        ) : FeedRow()
        data class ProofCard(val proof: DailySummaryMapper.ProofVerificationSummary) : FeedRow()
        data class TimelineHeader(val totalSlots: Int) : FeedRow()
        data class TimelineSlot(
            val slot: DailySummaryMapper.TimelineSlotItem,
            val expanded: Boolean
        ) : FeedRow()
        data class AnalyticsItem(
            val key: String,
            val title: String,
            val summaryValue: String,
            val detailLines: List<String>,
            val accentHex: String,
            val expanded: Boolean
        ) : FeedRow()
        data class WeeklyTrend(val trend: DailySummaryMapper.WeeklyTrendState) : FeedRow()
        data class FooterActions(val reportText: String, val speakText: String) : FeedRow()
    }

    fun show(
        activity: Activity,
        db: StrictRecordsLocalDb,
        isDevMode: Boolean,
        initialDate: String? = null,
        onSpeakRequested: (String) -> Unit = {}
    ) {
        val p = EverydayTropicalTheme.palette(activity)
        val density = activity.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()

        fun cardBg(fillHex: String, radiusDp: Int, borderHex: String? = null): GradientDrawable {
            return GradientDrawable().apply {
                setColor(Color.parseColor(fillHex))
                cornerRadius = dp(radiusDp).toFloat()
                if (borderHex != null) {
                    setStroke(dp(1).coerceAtLeast(1), Color.parseColor(borderHex))
                }
            }
        }

        val dialog = Dialog(
            activity,
            if (p.isLight) android.R.style.Theme_Light_NoTitleBar else android.R.style.Theme_Black_NoTitleBar
        )
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor(p.bg))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        // ── A. Compact Pinned Header + Date Navigation ──
        val headerBox = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor(p.modal))
            setPadding(dp(14), dp(12), dp(14), dp(10))
        }

        val topBar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        topBar.addView(ImageView(activity).apply {
            setImageResource(R.drawable.strict_bot_mascot)
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(dp(30), dp(30)).apply { rightMargin = dp(10) }
        })

        val titleCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val titleTv = TextView(activity).apply {
            text = "Daily Summary"
            textSize = 17f
            typeface = EverydayTropicalTheme.sansBold(activity)
            setTextColor(Color.parseColor(p.textPrimary))
        }
        val dateSubTv = TextView(activity).apply {
            text = ""
            textSize = 12f
            typeface = EverydayTropicalTheme.sansRegular(activity)
            setTextColor(Color.parseColor(p.textSecondary))
        }
        val snapshotMetaTv = TextView(activity).apply {
            text = ""
            textSize = 11f
            typeface = EverydayTropicalTheme.monoRegular(activity)
            setTextColor(Color.parseColor(p.teal))
        }
        titleCol.addView(titleTv)
        titleCol.addView(dateSubTv)
        titleCol.addView(snapshotMetaTv)
        topBar.addView(titleCol)

        val snapshotBadge = TextView(activity).apply {
            text = "Saved snapshot"
            textSize = 11f
            typeface = EverydayTropicalTheme.sansBold(activity)
            setTextColor(Color.parseColor(p.green))
            background = cardBg(p.greenSoft, 10, p.border)
            setPadding(dp(9), dp(4), dp(9), dp(4))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = dp(8) }
        }
        topBar.addView(snapshotBadge)

        val closeBtn = TextView(activity).apply {
            text = "✕"
            textSize = 16f
            gravity = Gravity.CENTER
            contentDescription = "Close Daily Summary"
            setTextColor(Color.parseColor(p.textSecondary))
            setPadding(dp(8), dp(4), dp(6), dp(4))
            setOnClickListener { dialog.dismiss() }
        }
        topBar.addView(closeBtn)
        headerBox.addView(topBar)

        // Compact single-row Date Navigation
        val dateNav = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = cardBg(p.surfaceLow, 10, p.border)
            setPadding(dp(6), dp(4), dp(6), dp(4))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }

        val prevBtn = TextView(activity).apply {
            text = "◀ Prev"
            textSize = 11.5f
            typeface = EverydayTropicalTheme.sansBold(activity)
            setTextColor(Color.parseColor(p.teal))
            setPadding(dp(10), dp(6), dp(10), dp(6))
        }
        val jumpDateTv = TextView(activity).apply {
            text = ""
            textSize = 12.5f
            typeface = EverydayTropicalTheme.monoBold(activity)
            setTextColor(Color.parseColor(p.textPrimary))
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val nextBtn = TextView(activity).apply {
            text = "Next ▶"
            textSize = 11.5f
            typeface = EverydayTropicalTheme.sansBold(activity)
            setTextColor(Color.parseColor(p.teal))
            setPadding(dp(10), dp(6), dp(10), dp(6))
        }
        dateNav.addView(prevBtn)
        dateNav.addView(jumpDateTv)
        dateNav.addView(nextBtn)
        headerBox.addView(dateNav)
        root.addView(headerBox)

        root.addView(View(activity).apply {
            setBackgroundColor(Color.parseColor(p.border))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1).coerceAtLeast(1))
        })

        // ── Lazy ListView Container ──
        val listView = ListView(activity).apply {
            divider = null
            dividerHeight = 0
            setBackgroundColor(Color.parseColor(p.bg))
            setPadding(dp(14), dp(8), dp(14), dp(16))
            clipToPadding = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        root.addView(listView)

        var selectedDate = initialDate?.takeIf { it.isNotBlank() } ?: db.nowDate()
        var currentModel: DailySummaryMapper.DailySummaryModel? = null
        var isLoading = false
        var remoteError: String? = null
        var isOffline = false
        var remoteNutritionJson: JSONObject? = null
        var activeRequestKey: String? = null

        var techExpanded = false
        val expandedSlots = mutableSetOf<String>()
        val expandedAnalytics = mutableSetOf<String>()
        val rows = mutableListOf<FeedRow>()

        lateinit var adapter: BaseAdapter

        fun rebuildRows() {
            rows.clear()
            val m = currentModel ?: return

            if (isLoading) {
                rows.add(FeedRow.Banner("Refreshing Snapshot", "Checking latest health & coins state…", p.teal))
            }
            if (isOffline) {
                rows.add(FeedRow.Banner("Offline Mode", "Showing saved local snapshot (${m.date}). Server sync unavailable.", p.amber))
            } else if (!remoteError.isNullOrBlank()) {
                rows.add(FeedRow.Banner("Partial Sync Notice", remoteError!!, p.amber))
            }
            if (m.isMissingHistory) {
                rows.add(
                    FeedRow.Banner(
                        "No Saved History",
                        "No saved Daily Summary snapshot or recorded activity exists for ${m.date}. Historical dates are kept immutable and never fabricated.",
                        p.textDim
                    )
                )
            } else if (m.isEmptyStudyDay) {
                rows.add(
                    FeedRow.Banner(
                        "Empty Study Day",
                        "No study sessions or proof submissions recorded for ${m.date} yet.",
                        p.teal
                    )
                )
            }

            rows.add(FeedRow.Hero(m.hero, techExpanded))
            rows.add(FeedRow.KpiGrid(m.kpi))
            rows.add(FeedRow.Categories(m.totalCategoryCompleted, m.totalCategoryScheduled, m.categories))
            rows.add(FeedRow.ProofCard(m.proofSummary))

            rows.add(FeedRow.TimelineHeader(m.timelineSlots.size))
            for (slot in m.timelineSlots) {
                rows.add(FeedRow.TimelineSlot(slot, slot.id in expandedSlots))
            }

            m.analytics.points?.let { pts ->
                rows.add(
                    FeedRow.AnalyticsItem(
                        key = "points",
                        title = "Points Earned & Deducted",
                        summaryValue = "${pts.verifiedScore} pts",
                        detailLines = listOfNotNull(
                            "Verified score: ${pts.verifiedScore} · Provisional: ${pts.provisionalPoints}",
                            "Earned today: +${pts.earnedPoints} · Penalties/Deducted: -${pts.deductedPoints}",
                            pts.privilegeLabel.takeIf { it.isNotBlank() }?.let { "Privilege: $it" }
                        ),
                        accentHex = p.green,
                        expanded = "points" in expandedAnalytics
                    )
                )
            }
            m.analytics.coins?.let { c ->
                val details = mutableListOf(
                    "Available coins: ${c.availableCoins} · Eligible balance: ${c.currentEligibleBalance} pts",
                    "${c.pointsToNextCoin} pts to next coin"
                )
                if (c.dateTransactionLines.isNotEmpty()) {
                    details.add("Transactions: " + c.dateTransactionLines.joinToString("; "))
                }
                rows.add(
                    FeedRow.AnalyticsItem(
                        key = "coins",
                        title = "Coins & Marketplace",
                        summaryValue = "${c.availableCoins} Coins",
                        detailLines = details,
                        accentHex = p.accentGoldText,
                        expanded = "coins" in expandedAnalytics
                    )
                )
            }
            m.analytics.nutrition?.let { n ->
                rows.add(
                    FeedRow.AnalyticsItem(
                        key = "nutrition",
                        title = "Daily Nutrition Summary",
                        summaryValue = n.caloriesDisplay,
                        detailLines = listOf(
                            "Protein: ${n.proteinDisplay} across ${n.mealCount} logged meal(s)",
                            "Dishes analyzed: ${n.analyzedDishes} · Confirmed: ${n.confirmedDishes}"
                        ),
                        accentHex = p.teal,
                        expanded = "nutrition" in expandedAnalytics
                    )
                )
            }
            m.analytics.gym?.let { g ->
                rows.add(
                    FeedRow.AnalyticsItem(
                        key = "gym",
                        title = "Gym & Routine Status",
                        summaryValue = g.status,
                        detailLines = listOf(g.detail),
                        accentHex = p.green,
                        expanded = "gym" in expandedAnalytics
                    )
                )
            }
            m.analytics.hydration?.let { h ->
                rows.add(
                    FeedRow.AnalyticsItem(
                        key = "hydration",
                        title = "Hydration Summary",
                        summaryValue = "${h.acceptedChecks} verified",
                        detailLines = listOf(
                            "Verified: ${h.acceptedChecks} · Pending: ${h.pendingChecks} · Rejected: ${h.rejectedChecks} · Exempt: ${h.exemptChecks}",
                            "Hydration points today: +${h.pointsEarned}"
                        ),
                        accentHex = p.teal,
                        expanded = "hydration" in expandedAnalytics
                    )
                )
            }
            m.analytics.deviceSync?.let { ds ->
                rows.add(
                    FeedRow.AnalyticsItem(
                        key = "sync",
                        title = "Device & Sync Health",
                        summaryValue = ds.pairingStatus,
                        detailLines = listOfNotNull(
                            "Paired device: ${ds.windowsDeviceName.ifBlank { "None" }} · AI: ${ds.aiStatusLabel}",
                            "Last sync: ${ds.lastSyncAt.ifBlank { "Never" }}",
                            ds.lastSyncError.takeIf { it.isNotBlank() }?.let { err ->
                                if (err.contains("terminated", ignoreCase = true)) {
                                    "Windows companion stopped — Your queued records are preserved. Reopen the PC companion to resume synchronization."
                                } else {
                                    "Sync notice: $err"
                                }
                            }
                        ),
                        accentHex = if (ds.isOffline) p.amber else p.teal,
                        expanded = "sync" in expandedAnalytics
                    )
                )
            }
            m.analytics.aiEvaluation?.let { ai ->
                val lines = mutableListOf<String>()
                if (ai.summaryText.isNotBlank()) lines.add(ai.summaryText)
                ai.observations.forEach { lines.add("Observation: $it") }
                ai.recommendations.forEach { lines.add("Next step: $it") }
                lines.add("OCR completed: ${ai.ocrCompleted} · Duplicate warnings: ${ai.duplicateWarnings}")
                lines.add("Designated Taufa Chat: ${ai.designatedTaufaChatId}")
                rows.add(
                    FeedRow.AnalyticsItem(
                        key = "ai_eval",
                        title = "AI Evaluation Details",
                        summaryValue = "${m.hero.overallPct}%",
                        detailLines = lines,
                        accentHex = p.green,
                        expanded = "ai_eval" in expandedAnalytics
                    )
                )
            }

            rows.add(FeedRow.WeeklyTrend(m.weeklyTrend))
            rows.add(FeedRow.FooterActions(m.formattedReportText, m.analytics.aiEvaluation?.summaryText.orEmpty()))
        }

        fun updateHeader() {
            val m = currentModel ?: return
            dateSubTv.text = m.formattedDate
            jumpDateTv.text = "📅 ${m.date}"
            snapshotBadge.text = if (m.isSavedSnapshot) "Saved snapshot" else "No snapshot"
            snapshotBadge.setTextColor(Color.parseColor(if (m.isSavedSnapshot) p.green else p.textDim))
            snapshotMetaTv.text = if (m.isSavedSnapshot) {
                "Snapshot v${m.snapshotVersion} (${m.snapshotHash.ifBlank { "local" }}) · ${m.timezone}"
            } else {
                "Historical record unavailable · ${m.timezone}"
            }
            nextBtn.alpha = if (m.canNavigateNext) 1.0f else 0.35f
            nextBtn.isEnabled = m.canNavigateNext
        }

        fun buildLocalModel(dateIso: String) {
            val today = db.nowDate()
            val summary = db.getDailySummaryForDate(dateIso, isDevMode)
            val isMissing = summary.optBoolean("is_missing_history", false)
            val activities = if (isMissing) emptyList() else db.getDailyActivities(dateIso)
            val reviews = if (isMissing) emptyList() else db.getDailyProofReviews(dateIso)
            val scoreEvents = if (isMissing) org.json.JSONArray() else db.getScoreEvents(dateIso, isDevMode)
            val trendRows = db.getSavedDailySummaryTrend(dateIso, 7, isDevMode)
            val hydration = if (dateIso == today) runCatching { HydrationManager.getDailySummary(activity) }.getOrNull() else null
            val coins = runCatching { CoinsMarketplaceManager.getCachedOverview(activity) }.getOrNull()
            val reg = runCatching { db.getDeviceRegistration() }.getOrNull()
            val aiHealth = runCatching { AiServiceHealthManager.getCachedHealthRecord(activity) }.getOrNull()
            val lastSyncAt = db.getConfigValue("last_sync_time", "")
            val lastSyncErr = db.getConfigValue("last_sync_error", "")
            val devSync = DailySummaryMapper.DeviceSyncAnalytics(
                windowsDeviceName = reg?.optString("windows_device_name").orEmpty(),
                pairingStatus = db.getConfigValue("pairing_status", if (db.isDeviceRegistered()) "REGISTERED" else "LOCAL"),
                lastSyncAt = lastSyncAt,
                lastSyncError = lastSyncErr,
                aiStatusLabel = aiHealth?.uiStatus ?: "Unknown",
                isOffline = isOffline
            )

            currentModel = DailySummaryMapper.build(
                date = dateIso,
                todayDate = today,
                summaryJson = summary,
                activities = activities,
                proofReviews = reviews,
                scoreEvents = scoreEvents,
                trendRows = trendRows,
                nutritionJson = remoteNutritionJson,
                hydrationSummary = hydration,
                coinsOverview = coins,
                deviceSync = devSync,
                aiProviderName = aiHealth?.activeProvider ?: "Taufa AI"
            )
            updateHeader()
            rebuildRows()
            adapter.notifyDataSetChanged()
        }

        fun loadDate(dateIso: String) {
            selectedDate = dateIso
            techExpanded = false
            expandedSlots.clear()
            expandedAnalytics.clear()
            remoteNutritionJson = null
            remoteError = null
            isOffline = false

            val reqKey = "daily_summary_$dateIso"
            if (activeRequestKey == reqKey) return
            activeRequestKey = reqKey
            isLoading = true

            // Safety timeout guard so a stalled journal callback never leaves activeRequestKey locked
            mainHandler.postDelayed({
                if (activeRequestKey == reqKey && dialog.isShowing) {
                    activeRequestKey = null
                    isLoading = false
                    updateHeader()
                    rebuildRows()
                    adapter.notifyDataSetChanged()
                }
            }, 6500L)

            bgExecutor.execute {
                runCatching {
                    buildLocalModelOnWorker(activity, db, dateIso, isDevMode)
                }.onSuccess { result ->
                    mainHandler.post {
                        if (activeRequestKey != reqKey || !dialog.isShowing) return@post
                        currentModel = result
                        isLoading = false
                        updateHeader()
                        rebuildRows()
                        adapter.notifyDataSetChanged()
                    }
                }.onFailure { err ->
                    mainHandler.post {
                        if (activeRequestKey != reqKey || !dialog.isShowing) return@post
                        isLoading = false
                        activeRequestKey = null
                        remoteError = err.message ?: "Failed loading snapshot"
                        buildLocalModel(dateIso)
                    }
                }

                // Single deduplicated async check for optional date nutrition journal if endpoint reachable
                val reachableBase = runCatching {
                    if (dateIso == db.nowDate()) db.discoverServerEndpoint(activity, scanLan = false) else null
                }.getOrNull()
                if (!reachableBase.isNullOrBlank()) {
                    HealthMaintenanceClient.getJournal(db, dateIso) { journal ->
                        mainHandler.post {
                            if (activeRequestKey != reqKey) return@post
                            activeRequestKey = null
                            isLoading = false
                            if (!dialog.isShowing) return@post
                            if (journal.optBoolean("success", false)) {
                                remoteNutritionJson = journal
                                isOffline = false
                                buildLocalModel(dateIso)
                            } else if (journal.has("error")) {
                                val errText = journal.optString("error", "")
                                if (errText.contains("connect", ignoreCase = true) || errText.contains("timeout", ignoreCase = true)) {
                                    isOffline = true
                                    buildLocalModel(dateIso)
                                }
                            }
                        }
                    }
                } else {
                    mainHandler.post {
                        if (activeRequestKey == reqKey) {
                            isOffline = reachableBase.isNullOrBlank()
                            isLoading = false
                            activeRequestKey = null
                            if (dialog.isShowing) buildLocalModel(dateIso)
                        }
                    }
                }
            }
        }

        adapter = object : BaseAdapter() {
            override fun getCount(): Int = rows.size
            override fun getItem(position: Int): Any = rows[position]
            override fun getItemId(position: Int): Long = position.toLong()
            override fun getViewTypeCount(): Int = 10
            override fun getItemViewType(position: Int): Int = when (rows[position]) {
                is FeedRow.Banner -> 0
                is FeedRow.Hero -> 1
                is FeedRow.KpiGrid -> 2
                is FeedRow.Categories -> 3
                is FeedRow.ProofCard -> 4
                is FeedRow.TimelineHeader -> 5
                is FeedRow.TimelineSlot -> 6
                is FeedRow.AnalyticsItem -> 7
                is FeedRow.WeeklyTrend -> 8
                is FeedRow.FooterActions -> 9
            }

            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val item = rows[position]
                val container = (convertView as? LinearLayout) ?: LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                }
                container.removeAllViews()
                container.setPadding(0, dp(4), 0, dp(4))

                when (item) {
                    is FeedRow.Banner -> renderBanner(activity, container, item, p, ::dp, ::cardBg)
                    is FeedRow.Hero -> renderHero(activity, container, item, p, ::dp, ::cardBg) {
                        techExpanded = !techExpanded
                        rebuildRows()
                        notifyDataSetChanged()
                    }
                    is FeedRow.KpiGrid -> renderKpiGrid(activity, container, item.kpi, p, ::dp, ::cardBg)
                    is FeedRow.Categories -> renderCategories(activity, container, item, p, ::dp, ::cardBg)
                    is FeedRow.ProofCard -> renderProofCard(activity, container, item.proof, p, ::dp, ::cardBg) {
                        EvidenceHistoryDialog(activity).show()
                    }
                    is FeedRow.TimelineHeader -> renderTimelineHeader(activity, container, item, p, ::dp)
                    is FeedRow.TimelineSlot -> renderTimelineSlot(activity, container, item, p, ::dp, ::cardBg) {
                        val id = item.slot.id
                        if (!expandedSlots.add(id)) expandedSlots.remove(id)
                        rebuildRows()
                        notifyDataSetChanged()
                    }
                    is FeedRow.AnalyticsItem -> renderAnalyticsItem(activity, container, item, p, ::dp, ::cardBg) {
                        if (!expandedAnalytics.add(item.key)) expandedAnalytics.remove(item.key)
                        rebuildRows()
                        notifyDataSetChanged()
                    }
                    is FeedRow.WeeklyTrend -> renderWeeklyTrend(activity, container, item.trend, p, ::dp, ::cardBg)
                    is FeedRow.FooterActions -> renderFooter(
                        activity, container, item, p, ::dp, ::cardBg,
                        onCopy = {
                            val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cm?.setPrimaryClip(ClipData.newPlainText("Daily Summary", item.reportText.ifBlank { item.speakText }))
                            Toast.makeText(activity, "Daily summary copied ✓", Toast.LENGTH_SHORT).show()
                        },
                        onSpeak = {
                            onSpeakRequested(item.speakText.ifBlank { "No summary available yet." })
                        },
                        onClose = { dialog.dismiss() }
                    )
                }
                return container
            }
        }
        listView.adapter = adapter

        prevBtn.setOnClickListener {
            val shifted = shiftIsoDate(selectedDate, -1)
            loadDate(shifted)
        }
        nextBtn.setOnClickListener {
            val shifted = shiftIsoDate(selectedDate, 1)
            if (shifted <= db.nowDate()) {
                loadDate(shifted)
            }
        }
        jumpDateTv.setOnClickListener {
            val parts = selectedDate.split("-")
            val y = parts.getOrNull(0)?.toIntOrNull() ?: 2026
            val m = (parts.getOrNull(1)?.toIntOrNull() ?: 12) - 1
            val d = parts.getOrNull(2)?.toIntOrNull() ?: 8
            DatePickerDialog(activity, { _, selY, selM, selD ->
                val picked = String.format(Locale.US, "%04d-%02d-%02d", selY, selM + 1, selD)
                if (picked <= db.nowDate()) {
                    loadDate(picked)
                } else {
                    Toast.makeText(activity, "Cannot view future dates.", Toast.LENGTH_SHORT).show()
                }
            }, y, m, d).show()
        }

        dialog.setContentView(root)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.parseColor(p.bg)))
            setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
        }
        dialog.show()
        buildLocalModel(selectedDate)
        EverydayTropicalTheme.applyThemeTypographyAndContrast(activity, root)
        loadDate(selectedDate)
    }

    private fun buildLocalModelOnWorker(
        context: Context,
        db: StrictRecordsLocalDb,
        dateIso: String,
        isDevMode: Boolean
    ): DailySummaryMapper.DailySummaryModel {
        val today = db.nowDate()
        val summary = db.getDailySummaryForDate(dateIso, isDevMode)
        val isMissing = summary.optBoolean("is_missing_history", false)
        val activities = if (isMissing) emptyList() else db.getDailyActivities(dateIso)
        val reviews = if (isMissing) emptyList() else db.getDailyProofReviews(dateIso)
        val scoreEvents = if (isMissing) org.json.JSONArray() else db.getScoreEvents(dateIso, isDevMode)
        val trendRows = db.getSavedDailySummaryTrend(dateIso, 7, isDevMode)
        val hydration = if (dateIso == today) runCatching { HydrationManager.getDailySummary(context) }.getOrNull() else null
        val coins = runCatching { CoinsMarketplaceManager.getCachedOverview(context) }.getOrNull()
        val reg = runCatching { db.getDeviceRegistration() }.getOrNull()
        val aiHealth = runCatching { AiServiceHealthManager.getCachedHealthRecord(context) }.getOrNull()
        val devSync = DailySummaryMapper.DeviceSyncAnalytics(
            windowsDeviceName = reg?.optString("windows_device_name").orEmpty(),
            pairingStatus = db.getConfigValue("pairing_status", if (db.isDeviceRegistered()) "REGISTERED" else "LOCAL"),
            lastSyncAt = db.getConfigValue("last_sync_time", ""),
            lastSyncError = db.getConfigValue("last_sync_error", ""),
            aiStatusLabel = aiHealth?.uiStatus ?: "Unknown",
            isOffline = db.discoverServerEndpoint(context, scanLan = false).isNullOrBlank()
        )
        return DailySummaryMapper.build(
            date = dateIso,
            todayDate = today,
            summaryJson = summary,
            activities = activities,
            proofReviews = reviews,
            scoreEvents = scoreEvents,
            trendRows = trendRows,
            nutritionJson = null,
            hydrationSummary = hydration,
            coinsOverview = coins,
            deviceSync = devSync,
            aiProviderName = aiHealth?.activeProvider ?: "Taufa AI"
        )
    }

    private fun shiftIsoDate(dateIso: String, deltaDays: Int): String {
        return try {
            val tz = TimeZone.getTimeZone("Asia/Kolkata")
            val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = tz }
            val dt = sdf.parse(dateIso) ?: return dateIso
            val cal = Calendar.getInstance(tz).apply {
                time = dt
                add(Calendar.DAY_OF_YEAR, deltaDays)
            }
            sdf.format(cal.time)
        } catch (_: Exception) {
            dateIso
        }
    }

    private fun renderBanner(
        ctx: Context,
        root: LinearLayout,
        row: FeedRow.Banner,
        p: EverydayTropicalTheme.TropicalPalette,
        dp: (Int) -> Int,
        cardBg: (String, Int, String?) -> GradientDrawable
    ) {
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg(p.surfaceLow, 12, row.accentHex)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        card.addView(TextView(ctx).apply {
            text = row.title
            textSize = 12f
            typeface = EverydayTropicalTheme.sansBold(ctx)
            setTextColor(Color.parseColor(row.accentHex))
        })
        card.addView(TextView(ctx).apply {
            text = row.message
            textSize = 11.5f
            setTextColor(Color.parseColor(p.textSecondary))
            setPadding(0, dp(2), 0, 0)
        })
        root.addView(card)
    }

    private fun renderHero(
        ctx: Context,
        root: LinearLayout,
        row: FeedRow.Hero,
        p: EverydayTropicalTheme.TropicalPalette,
        dp: (Int) -> Int,
        cardBg: (String, Int, String?) -> GradientDrawable,
        onToggleTech: () -> Unit
    ) {
        val h = row.hero
        val accentHex = if (h.gate2Eligible) p.green else p.amber
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg(p.surfaceSolid, 14, p.border)
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }

        val topRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topRow.addView(TextView(ctx).apply {
            text = "Daily productivity"
            textSize = 12.5f
            typeface = EverydayTropicalTheme.sansBold(ctx)
            setTextColor(Color.parseColor(p.textSecondary))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        topRow.addView(TextView(ctx).apply {
            text = if (h.gate2Eligible) "Gate 2: Eligible" else "Gate 2: Ineligible"
            textSize = 11f
            typeface = EverydayTropicalTheme.sansBold(ctx)
            setTextColor(Color.parseColor(accentHex))
            background = cardBg(if (h.gate2Eligible) p.greenSoft else p.amberSoft, 8, null)
            setPadding(dp(8), dp(3), dp(8), dp(3))
        })
        card.addView(topRow)

        val metricRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
        }
        metricRow.addView(TextView(ctx).apply {
            text = "${h.overallPct}%"
            textSize = 30f
            typeface = EverydayTropicalTheme.monoBold(ctx)
            setTextColor(Color.parseColor(p.textPrimary))
            setPadding(0, 0, dp(10), 0)
        })
        metricRow.addView(TextView(ctx).apply {
            text = "${h.evaluationCategory}\n${h.disciplineClassification}"
            textSize = 12f
            setTextColor(Color.parseColor(p.textSecondary))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        card.addView(metricRow)

        card.addView(createProgressBar(ctx, h.overallPct, accentHex, p.floating, dp(7)).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(7)).apply {
                topMargin = dp(8)
            }
        })

        if (h.gate2Eligible && !h.youtubeOverrideWindow.isNullOrBlank()) {
            card.addView(TextView(ctx).apply {
                text = "YouTube override window: ${h.youtubeOverrideWindow}"
                textSize = 11.5f
                typeface = EverydayTropicalTheme.sansBold(ctx)
                setTextColor(Color.parseColor(p.teal))
                setPadding(0, dp(8), 0, 0)
            })
        }

        card.addView(TextView(ctx).apply {
            text = if (row.expandedTech) "▾ Hide Technical Details" else "▸ Technical Details (Taufa Chat & Snapshot)"
            textSize = 11f
            typeface = EverydayTropicalTheme.sansBold(ctx)
            setTextColor(Color.parseColor(p.textDim))
            setPadding(0, dp(10), 0, dp(2))
            setOnClickListener { onToggleTech() }
        })

        if (row.expandedTech) {
            card.addView(TextView(ctx).apply {
                text = "Provider: ${h.aiProvider}\nDesignated Taufa Chat: ${h.designatedTaufaChatId}\nHash: ${h.snapshotHash.ifBlank { "N/A" }} · Generated: ${h.generatedAt.ifBlank { "On-demand" }}"
                textSize = 11f
                typeface = EverydayTropicalTheme.monoRegular(ctx)
                setTextColor(Color.parseColor(p.textSecondary))
                setPadding(0, dp(4), 0, 0)
            })
        }
        root.addView(card)
    }

    private fun renderKpiGrid(
        ctx: Context,
        root: LinearLayout,
        kpi: DailySummaryMapper.KpiSummary,
        p: EverydayTropicalTheme.TropicalPalette,
        dp: (Int) -> Int,
        cardBg: (String, Int, String?) -> GradientDrawable
    ) {
        fun addCell(rowLayout: LinearLayout, icon: String, value: String, label: String, accentHex: String, isRight: Boolean) {
            val cell = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                background = cardBg(p.surfaceSolid, 12, p.border)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (isRight) leftMargin = dp(4) else rightMargin = dp(4)
                }
            }
            val valRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            valRow.addView(TextView(ctx).apply {
                text = value
                textSize = 20f
                typeface = EverydayTropicalTheme.monoBold(ctx)
                setTextColor(Color.parseColor(p.textPrimary))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            valRow.addView(TextView(ctx).apply {
                text = icon
                textSize = 13f
                setTextColor(Color.parseColor(accentHex))
            })
            cell.addView(valRow)
            cell.addView(TextView(ctx).apply {
                text = label
                textSize = 11f
                setTextColor(Color.parseColor(p.textSecondary))
                setPadding(0, dp(3), 0, 0)
            })
            rowLayout.addView(cell)
        }

        val row1 = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        addCell(row1, "⏱", kpi.studyTimeLabel, "Total study time", p.teal, isRight = false)
        addCell(row1, "✓", "${kpi.verifiedSessions}", "Verified sessions", p.green, isRight = true)
        root.addView(row1)

        val row2 = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        addCell(row2, "📄", "${kpi.approvedProofs}", "Approved proofs", p.accentGoldText, isRight = false)
        addCell(row2, "⚠", "${kpi.missedCheckpoints}", "Missed checkpoints", if (kpi.missedCheckpoints > 0) p.error else p.textDim, isRight = true)
        root.addView(row2)
    }

    private fun renderCategories(
        ctx: Context,
        root: LinearLayout,
        row: FeedRow.Categories,
        p: EverydayTropicalTheme.TropicalPalette,
        dp: (Int) -> Int,
        cardBg: (String, Int, String?) -> GradientDrawable
    ) {
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg(p.surfaceSolid, 14, p.border)
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        val hdr = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        hdr.addView(TextView(ctx).apply {
            text = "Study Activity Categorization"
            textSize = 13f
            typeface = EverydayTropicalTheme.sansBold(ctx)
            setTextColor(Color.parseColor(p.textPrimary))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        hdr.addView(TextView(ctx).apply {
            text = if (row.totalScheduled > 0) "${row.totalCompleted}/${row.totalScheduled}" else "Not scheduled"
            textSize = 12f
            typeface = EverydayTropicalTheme.monoBold(ctx)
            setTextColor(Color.parseColor(p.green))
        })
        card.addView(hdr)

        for (cat in row.items) {
            val catRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(8) }
            }
            val line = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            line.addView(TextView(ctx).apply {
                text = cat.name
                textSize = 11.5f
                setTextColor(Color.parseColor(p.textPrimary))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            line.addView(TextView(ctx).apply {
                text = cat.displayCount
                textSize = 11f
                typeface = EverydayTropicalTheme.monoRegular(ctx)
                setTextColor(Color.parseColor(if (cat.isNotScheduled) p.textDim else p.teal))
            })
            catRow.addView(line)
            if (!cat.isNotScheduled) {
                catRow.addView(createProgressBar(ctx, cat.progressPct, p.teal, p.floating, dp(5)).apply {
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(5)).apply {
                        topMargin = dp(4)
                    }
                })
            }
            card.addView(catRow)
        }
        root.addView(card)
    }

    private fun renderProofCard(
        ctx: Context,
        root: LinearLayout,
        proof: DailySummaryMapper.ProofVerificationSummary,
        p: EverydayTropicalTheme.TropicalPalette,
        dp: (Int) -> Int,
        cardBg: (String, Int, String?) -> GradientDrawable,
        onOpenProofHistory: () -> Unit
    ) {
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg(p.surfaceSolid, 14, p.border)
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        val hdr = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        hdr.addView(TextView(ctx).apply {
            text = "Evidence Verification"
            textSize = 13f
            typeface = EverydayTropicalTheme.sansBold(ctx)
            setTextColor(Color.parseColor(p.textPrimary))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        hdr.addView(TextView(ctx).apply {
            text = "Open Proof History →"
            textSize = 11.5f
            typeface = EverydayTropicalTheme.sansBold(ctx)
            setTextColor(Color.parseColor(p.accentGoldText))
            setOnClickListener { onOpenProofHistory() }
        })
        card.addView(hdr)

        val grid = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        fun addMetric(label: String, count: Int, colorHex: String) {
            val col = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            col.addView(TextView(ctx).apply {
                text = "$count"
                textSize = 16f
                typeface = EverydayTropicalTheme.monoBold(ctx)
                setTextColor(Color.parseColor(colorHex))
            })
            col.addView(TextView(ctx).apply {
                text = label
                textSize = 10.5f
                setTextColor(Color.parseColor(p.textSecondary))
            })
            grid.addView(col)
        }
        addMetric("Verified", proof.verified, p.green)
        addMetric("Pending", proof.pending, p.amber)
        addMetric("Rejected", proof.rejected, p.error)
        addMetric("Missed", proof.missed, p.textDim)
        card.addView(grid)

        card.addView(TextView(ctx).apply {
            text = "Total evidence processed: ${proof.totalProcessed} · OCR: ${proof.ocrCompleted}"
            textSize = 11f
            setTextColor(Color.parseColor(p.textDim))
            setPadding(0, dp(8), 0, 0)
        })
        root.addView(card)
    }

    private fun renderTimelineHeader(
        ctx: Context,
        root: LinearLayout,
        row: FeedRow.TimelineHeader,
        p: EverydayTropicalTheme.TropicalPalette,
        dp: (Int) -> Int
    ) {
        val hdr = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(8), dp(2), dp(2))
        }
        hdr.addView(TextView(ctx).apply {
            text = "Hourly Discipline Timeline"
            textSize = 13.5f
            typeface = EverydayTropicalTheme.sansBold(ctx)
            setTextColor(Color.parseColor(p.textPrimary))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        hdr.addView(TextView(ctx).apply {
            text = "${row.totalSlots} slots · Tap to expand"
            textSize = 10.5f
            setTextColor(Color.parseColor(p.textDim))
        })
        root.addView(hdr)
    }

    private fun renderTimelineSlot(
        ctx: Context,
        root: LinearLayout,
        row: FeedRow.TimelineSlot,
        p: EverydayTropicalTheme.TropicalPalette,
        dp: (Int) -> Int,
        cardBg: (String, Int, String?) -> GradientDrawable,
        onToggleExpand: () -> Unit
    ) {
        val s = row.slot
        val (statusTextHex, statusBgHex) = when (s.status) {
            DailySummaryMapper.TimelineSlotStatus.VERIFIED,
            DailySummaryMapper.TimelineSlotStatus.COMPLETED -> p.green to p.greenSoft
            DailySummaryMapper.TimelineSlotStatus.PENDING -> p.amber to p.amberSoft
            DailySummaryMapper.TimelineSlotStatus.REJECTED,
            DailySummaryMapper.TimelineSlotStatus.MISSED -> p.error to p.errorSoft
            DailySummaryMapper.TimelineSlotStatus.EXCUSED -> p.teal to p.tealSoft
            DailySummaryMapper.TimelineSlotStatus.NOT_SCHEDULED -> p.textDim to p.surfaceLow
        }

        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg(p.surfaceSolid, 10, p.border)
            setPadding(dp(11), dp(8), dp(11), dp(8))
            setOnClickListener { onToggleExpand() }
        }

        val mainRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        mainRow.addView(TextView(ctx).apply {
            text = s.timeRange
            textSize = 11f
            typeface = EverydayTropicalTheme.monoBold(ctx)
            setTextColor(Color.parseColor(p.textSecondary))
            layoutParams = LinearLayout.LayoutParams(dp(86), ViewGroup.LayoutParams.WRAP_CONTENT)
        })
        val midCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(6)
            }
        }
        midCol.addView(TextView(ctx).apply {
            text = s.activityName
            textSize = 12f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(Color.parseColor(if (s.status == DailySummaryMapper.TimelineSlotStatus.NOT_SCHEDULED) p.textDim else p.textPrimary))
        })
        if (s.hasSubmission || s.pointsDelta != 0) {
            val ptsPart = when {
                s.pointsDelta > 0 -> "+${s.pointsDelta} pts"
                s.pointsDelta < 0 -> "${s.pointsDelta} pts"
                else -> ""
            }
            val subPart = if (s.hasSubmission) "Submitted" else ""
            val metaLine = listOf(subPart, ptsPart).filter { it.isNotBlank() }.joinToString(" · ")
            midCol.addView(TextView(ctx).apply {
                text = metaLine
                textSize = 11f
                setTextColor(Color.parseColor(if (s.pointsDelta < 0) p.error else p.teal))
            })
        }
        mainRow.addView(midCol)

        mainRow.addView(TextView(ctx).apply {
            text = s.status.label
            textSize = 11f
            typeface = EverydayTropicalTheme.sansBold(ctx)
            setTextColor(Color.parseColor(statusTextHex))
            background = cardBg(statusBgHex, 8, null)
            setPadding(dp(8), dp(3), dp(8), dp(3))
        })
        card.addView(mainRow)

        if (row.expanded) {
            val details = buildList {
                if (s.submittedAt.isNotBlank()) add("Submitted at: ${s.submittedAt}")
                if (s.validationRule.isNotBlank()) add("Rule: ${s.validationRule}")
                if (s.reviewDecision.isNotBlank()) add("Decision: ${s.reviewDecision}")
                if (s.reviewNote.isNotBlank()) add("Note: ${s.reviewNote}")
                if (s.evidenceId.isNotBlank()) add("Evidence ID: ${s.evidenceId}")
                if (isEmpty()) add("Status: ${s.status.label} (${s.timeRange})")
            }.joinToString("\n")
            card.addView(TextView(ctx).apply {
                text = details
                textSize = 11f
                setTextColor(Color.parseColor(p.textSecondary))
                setPadding(0, dp(6), 0, 0)
            })
        }
        root.addView(card)
    }

    private fun renderAnalyticsItem(
        ctx: Context,
        root: LinearLayout,
        row: FeedRow.AnalyticsItem,
        p: EverydayTropicalTheme.TropicalPalette,
        dp: (Int) -> Int,
        cardBg: (String, Int, String?) -> GradientDrawable,
        onToggle: () -> Unit
    ) {
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg(p.surfaceSolid, 12, p.border)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setOnClickListener { onToggle() }
        }
        val hdr = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        hdr.addView(TextView(ctx).apply {
            text = (if (row.expanded) "▾ " else "▸ ") + row.title
            textSize = 12f
            typeface = EverydayTropicalTheme.sansBold(ctx)
            setTextColor(Color.parseColor(p.textPrimary))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        hdr.addView(TextView(ctx).apply {
            text = row.summaryValue
            textSize = 11.5f
            typeface = EverydayTropicalTheme.monoBold(ctx)
            setTextColor(Color.parseColor(row.accentHex))
        })
        card.addView(hdr)
        if (row.expanded) {
            for (line in row.detailLines) {
                card.addView(TextView(ctx).apply {
                    text = line
                    textSize = 11f
                    setTextColor(Color.parseColor(p.textSecondary))
                    setPadding(0, dp(4), 0, 0)
                })
            }
        }
        root.addView(card)
    }

    private fun renderWeeklyTrend(
        ctx: Context,
        root: LinearLayout,
        trend: DailySummaryMapper.WeeklyTrendState,
        p: EverydayTropicalTheme.TropicalPalette,
        dp: (Int) -> Int,
        cardBg: (String, Int, String?) -> GradientDrawable
    ) {
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg(p.surfaceSolid, 14, p.border)
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        card.addView(TextView(ctx).apply {
            text = "Weekly Comparison & Trends"
            textSize = 13f
            typeface = EverydayTropicalTheme.sansBold(ctx)
            setTextColor(Color.parseColor(p.textPrimary))
        })
        if (!trend.hasEnoughHistory) {
            card.addView(TextView(ctx).apply {
                text = "Insufficient saved historical snapshots yet (${trend.points.size} day recorded). Saved daily snapshots will appear here automatically."
                textSize = 11.5f
                setTextColor(Color.parseColor(p.textDim))
                setPadding(0, dp(6), 0, 0)
            })
        } else {
            for (pt in trend.points) {
                val barRow = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(7) }
                }
                barRow.addView(TextView(ctx).apply {
                    text = pt.shortLabel
                    textSize = 11f
                    typeface = EverydayTropicalTheme.monoRegular(ctx)
                    setTextColor(Color.parseColor(p.textSecondary))
                    layoutParams = LinearLayout.LayoutParams(dp(56), ViewGroup.LayoutParams.WRAP_CONTENT)
                })
                barRow.addView(createProgressBar(ctx, pt.productivityPct, p.green, p.floating, dp(7)).apply {
                    layoutParams = LinearLayout.LayoutParams(0, dp(7), 1f).apply {
                        leftMargin = dp(6); rightMargin = dp(8)
                    }
                })
                barRow.addView(TextView(ctx).apply {
                    text = "${pt.productivityPct}% · ${pt.verifiedScore}pt"
                    textSize = 11f
                    typeface = EverydayTropicalTheme.monoBold(ctx)
                    setTextColor(Color.parseColor(p.textPrimary))
                })
                card.addView(barRow)
            }
        }
        root.addView(card)
    }

    private fun renderFooter(
        ctx: Context,
        root: LinearLayout,
        row: FeedRow.FooterActions,
        p: EverydayTropicalTheme.TropicalPalette,
        dp: (Int) -> Int,
        cardBg: (String, Int, String?) -> GradientDrawable,
        onCopy: () -> Unit,
        onSpeak: () -> Unit,
        onClose: () -> Unit
    ) {
        val bar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(8), 0, dp(8))
        }
        fun btn(label: String, textHex: String, fillHex: String, onClick: () -> Unit): TextView {
            return TextView(ctx).apply {
                text = label
                textSize = 12f
                typeface = EverydayTropicalTheme.sansBold(ctx)
                setTextColor(Color.parseColor(textHex))
                background = cardBg(fillHex, 10, p.border)
                setPadding(dp(12), dp(8), dp(12), dp(8))
                setOnClickListener { onClick() }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { leftMargin = dp(8) }
            }
        }
        bar.addView(btn("Copy", p.teal, p.surfaceLow, onCopy))
        bar.addView(btn("Speak", p.green, p.surfaceLow, onSpeak))
        bar.addView(btn("Close", p.onAccent, p.accentGold, onClose))
        root.addView(bar)
    }

    private fun createProgressBar(
        ctx: Context,
        progressPct: Int,
        fillHex: String,
        trackHex: String,
        heightPx: Int
    ): ProgressBar {
        val bgShape = GradientDrawable().apply {
            setColor(Color.parseColor(trackHex))
            cornerRadius = heightPx.toFloat()
        }
        val fgShape = GradientDrawable().apply {
            setColor(Color.parseColor(fillHex))
            cornerRadius = heightPx.toFloat()
        }
        val clip = ClipDrawable(fgShape, Gravity.START, ClipDrawable.HORIZONTAL)
        val ld = LayerDrawable(arrayOf(bgShape, clip)).apply {
            setId(0, android.R.id.background)
            setId(1, android.R.id.progress)
        }
        return ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = progressPct.coerceIn(0, 100)
            progressDrawable = ld
        }
    }
}
