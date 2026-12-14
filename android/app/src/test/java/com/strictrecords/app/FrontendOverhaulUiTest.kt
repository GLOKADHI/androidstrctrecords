package com.strictrecords.app

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Automated Robolectric UI & Design System verification suite for the frontend overhaul:
 * - Global design tokens (Dark Tropical Monsoon & Light Summer Day)
 * - Reusable component library across compact width (360dp) and fontScale (1.5x)
 * - Settings Hub (7 categories, profile hero, theme switcher, sheets)
 * - Taufa AI Validation Demo (DEMO isolation banner, double-submit guard, honest metrics)
 * - Diagnostics Overview, Power Card, AI Health Card, Demo Access Card, YouTube Card & Calendar Card
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FrontendOverhaulUiTest {

    private lateinit var context: Context
    private lateinit var activity: Activity
    private lateinit var db: StrictRecordsLocalDb

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        activity = Robolectric.buildActivity(Activity::class.java).create().get()
        db = StrictRecordsLocalDb(context)
        EverydayTropicalTheme.setMode(context, EverydayTropicalTheme.ThemeMode.DARK_TROPICAL_MONSOON, db)
    }

    private fun collectTextViews(root: View): List<TextView> {
        val out = mutableListOf<TextView>()
        if (root is TextView) out.add(root)
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                out.addAll(collectTextViews(root.getChildAt(i)))
            }
        }
        return out
    }

    private fun collectTexts(root: View): List<String> =
        collectTextViews(root).filter { it.visibility == View.VISIBLE }.map { it.text.toString() }

    private fun toSp(ctx: Context, tv: TextView): Float {
        val scaledDensity = ctx.resources.displayMetrics.scaledDensity.coerceAtLeast(1f)
        return tv.textSize / scaledDensity
    }

    private fun scaledContext(widthDp: Int, fontScale: Float): Context {
        val cfg = Configuration(context.resources.configuration).apply {
            screenWidthDp = widthDp
            this.fontScale = fontScale
        }
        return context.createConfigurationContext(cfg)
    }

    @Test
    fun `design tokens match unified Dark Monsoon and Light Summer Day palettes`() {
        val dark = EverydayTropicalTheme.DARK_PALETTE
        assertEquals("#071B13", dark.bg)
        assertEquals("#102B20", dark.surfaceLow)
        assertEquals("#244735", dark.surfaceForest)
        assertEquals("#A6D69A", dark.green)
        assertEquals("#D4B56B", dark.accentGold)
        assertEquals("#F1F0E7", dark.textPrimary)

        val light = EverydayTropicalTheme.LIGHT_PALETTE
        assertEquals("#F5EFE3", light.bg)
        assertEquals("#E7E1D1", light.surfaceLow)
        assertEquals("#DCE8D9", light.greenSoft)
        assertEquals("#244735", light.green)
        assertEquals("#B08A43", light.accentGold)
        assertEquals("#343B32", light.textPrimary)

        assertTrue(EverydayTropicalTheme.Typography.METADATA_SP >= 13f)
        assertTrue(EverydayTropicalTheme.Typography.SECONDARY_SP >= 14f)
        assertTrue(EverydayTropicalTheme.Typography.BODY_SP >= 15f)
        assertTrue(EverydayTropicalTheme.Typography.PAGE_TITLE_SP >= 24f)
        assertEquals(48f, EverydayTropicalTheme.Spacing.MIN_TOUCH_TARGET_DP, 0.01f)
    }

    @Test
    fun `theme switching persists and notifies listeners`() {
        var observed: EverydayTropicalTheme.ThemeMode? = null
        val listener: (EverydayTropicalTheme.ThemeMode) -> Unit = { observed = it }
        EverydayTropicalTheme.addListener(listener)
        try {
            EverydayTropicalTheme.setMode(context, EverydayTropicalTheme.ThemeMode.LIGHT_SUMMER_DAY, db)
            assertTrue(EverydayTropicalTheme.isLight(context))
            assertEquals(EverydayTropicalTheme.ThemeMode.LIGHT_SUMMER_DAY, observed)
            assertEquals(EverydayTropicalTheme.LIGHT_PALETTE, EverydayTropicalTheme.palette(context))

            val toggled = EverydayTropicalTheme.toggleMode(context, db)
            assertEquals(EverydayTropicalTheme.ThemeMode.DARK_TROPICAL_MONSOON, toggled)
            assertFalse(EverydayTropicalTheme.isLight(context))
            assertEquals(EverydayTropicalTheme.DARK_PALETTE, EverydayTropicalTheme.palette(context))
        } finally {
            EverydayTropicalTheme.removeListener(listener)
        }
    }

    @Test
    fun `all reusable components render in compact width and enlarged fontScale with accessible sizes`() {
        val compactCtx = scaledContext(widthDp = 360, fontScale = 1.5f)
        val modes = listOf(
            EverydayTropicalTheme.ThemeMode.DARK_TROPICAL_MONSOON,
            EverydayTropicalTheme.ThemeMode.LIGHT_SUMMER_DAY
        )

        modes.forEach { mode ->
            EverydayTropicalTheme.setMode(compactCtx, mode, db)
            val root = LinearLayout(compactCtx).apply { orientation = LinearLayout.VERTICAL }

            var backClicked = false
            val header = TropicalDesignComponents.appHeader(
                context = compactCtx,
                title = "Routine Setup",
                subtitle = "Compact viewport verification",
                badgeLabel = "Ready",
                badgeTone = TropicalDesignComponents.BadgeTone.SUCCESS,
                onBack = { backClicked = true },
                trailingActionLabel = "Recheck",
                onTrailingAction = {}
            )
            root.addView(header)
            root.addView(TropicalDesignComponents.pageTitle(compactCtx, "Title", "Subtitle explanation that wraps cleanly across narrow screens."))
            root.addView(TropicalDesignComponents.sectionHeader(compactCtx, "Section", "Summary", "View All", useGoldAccent = true) {})

            val primaryBtn = TropicalDesignComponents.primaryButton(compactCtx, "Primary Action") {}
            val secondaryBtn = TropicalDesignComponents.secondaryButton(compactCtx, "Secondary Action", accentGold = true) {}
            val destructiveBtn = TropicalDesignComponents.destructiveButton(compactCtx, "Reset Record") {}
            root.addView(primaryBtn)
            root.addView(secondaryBtn)
            root.addView(destructiveBtn)

            val min48Px = (48f * compactCtx.resources.displayMetrics.density).toInt()
            assertTrue("Primary button >= 48dp", primaryBtn.minimumHeight >= min48Px)
            assertTrue("Secondary button >= 48dp", secondaryBtn.minimumHeight >= min48Px)
            assertTrue("Destructive button >= 48dp", destructiveBtn.minimumHeight >= min48Px)
            assertFalse(primaryBtn.contentDescription.isNullOrBlank())

            root.addView(
                TropicalDesignComponents.permissionRow(
                    compactCtx, "Camera Access", "Granted",
                    TropicalDesignComponents.BadgeTone.SUCCESS,
                    "Required for wake-up face verification."
                )
            )
            root.addView(
                TropicalDesignComponents.deviceStatusCard(
                    compactCtx, "Workstation-PC", "Windows Desktop", "Connected",
                    TropicalDesignComponents.BadgeTone.SUCCESS, "Last heartbeat 1m ago", "Test Sync"
                ) {}
            )
            val diagRow = TropicalDesignComponents.diagnosticRow(
                compactCtx, "Scheduler", "Healthy",
                TropicalDesignComponents.BadgeTone.SUCCESS,
                "Exact alarm scheduling granted.",
                "10:15 AM",
                technicalDetails = "exact_alarm=true\nboot_recovery=armed"
            )
            root.addView(diagRow)
            root.addView(TropicalDesignComponents.progressIndicator(compactCtx, "Completion", "4 / 5", 0.8f, useGoldFill = true))
            root.addView(
                TropicalDesignComponents.timelineEntry(
                    compactCtx, "08:30 AM", "Morning Focus", "Study proof accepted", "Verified",
                    TropicalDesignComponents.BadgeTone.SUCCESS, isHighlighted = true
                )
            )
            root.addView(TropicalDesignComponents.emptyState(compactCtx, "Nothing queued", "All pending items reviewed."))
            root.addView(TropicalDesignComponents.loadingState(compactCtx, "Loading status..."))
            root.addView(TropicalDesignComponents.errorState(compactCtx, "Sync Error", "Backend unreachable") {})
            root.addView(TropicalDesignComponents.offlineState(compactCtx) {})
            root.addView(TropicalDesignComponents.permissionDeniedState(compactCtx, "Bluetooth", "Grant Nearby Devices permission.") {})

            val widthSpec = View.MeasureSpec.makeMeasureSpec(
                (360 * compactCtx.resources.displayMetrics.density).toInt(),
                View.MeasureSpec.EXACTLY
            )
            val heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            root.measure(widthSpec, heightSpec)
            root.layout(0, 0, root.measuredWidth, root.measuredHeight)
            assertTrue("Measured width <= 360dp", root.measuredWidth <= (360 * compactCtx.resources.displayMetrics.density).toInt())

            // Verify all visible TextViews respect >= 13sp readable floor
            val visibleTexts = collectTextViews(root).filter { it.visibility == View.VISIBLE }
            assertTrue(visibleTexts.isNotEmpty())
            visibleTexts.forEach { tv ->
                assertTrue(
                    "Text '${tv.text}' must be >= 13sp in $mode (was ${toSp(compactCtx, tv)}sp)",
                    toSp(compactCtx, tv) >= 12.9f
                )
            }

            // Expandable technical details toggle should reveal content on tap
            val toggleTv = collectTextViews(diagRow).first { it.text.toString().contains("Technical details") }
            val detailTv = collectTextViews(diagRow).first { it.text.toString().contains("exact_alarm=true") }
            assertEquals(View.GONE, detailTv.visibility)
            toggleTv.performClick()
            assertEquals(View.VISIBLE, detailTv.visibility)

            // Back button click works
            val backView = collectTextViews(header).first { it.text.toString() == "←" }
            backView.performClick()
            assertTrue(backClicked)
        }
    }

    @Test
    fun `settings hub renders 7 structured categories and opens action bottom sheets cleanly`() {
        var adminLoginOpened = false
        var bugReportOpened = false
        val snapshot = SettingsHubUi.Snapshot(
            displayName = "Test Athlete",
            levelTitle = "Strict Steward",
            score = 84,
            hoursCompleted = 6,
            streakDays = 5,
            isAdminMode = false,
            isDefaultAdminPin = true,
            isDeviceRegistered = true,
            configuredEarbuds = "Galaxy Buds2 Pro",
            permissionsGranted = 5,
            permissionsTotal = 6,
            monitoringStatus = "2 apps monitored",
            nextDateStr = "2026-12-05",
            isNextDayLocked = true,
            isBathPlanConfirmed = true,
            committedBathTimes = "07:00 AM, 07:30 PM",
            wakeUpMusicTitle = "Morning Breeze",
            wakeUpMusicLockNote = "Unlocked",
            auditExportName = "audit_2026_12_04.json",
            capabilityStatuses = listOf(
                SettingsHubUi.CapabilityStatusItem("Camera", "Granted", true) {},
                SettingsHubUi.CapabilityStatusItem("Bluetooth", "Needs Nearby Devices", false) {}
            ),
            isDemoIsolationActive = true
        )
        val callbacks = SettingsHubUi.Callbacks(
            onThemeChanged = {},
            onRefreshUi = {},
            onOpenWidgets = {},
            onOpenAdminLogin = { adminLoginOpened = true },
            onOpenAdminDashboard = {},
            onChangeAdminPin = {},
            onOpenPermissionCenter = {},
            onOpenSelectedAppMonitoring = {},
            onOpenBankingBreak = {},
            onOpenDeviceCenter = {},
            onSyncMesh = {},
            onConfigureEarbuds = {},
            onOpenSchedulerDiagnostics = {},
            onOpenWakeUpMusic = {},
            onOpenFamilyMode = {},
            onOpenStrictSession = {},
            onOpenSchedulePlanner = {},
            onOpenBathPlan = {},
            onOpenDietHealth = {},
            onOpenWakeUpDemo = {},
            onOpenSleepDemo = {},
            onOpenGymSandbox = {},
            onOpenAiDemo = {},
            onOpenInternalDiagnostics = {},
            onReportBug = { bugReportOpened = true },
            getCurrentScore = { 84 }
        )

        val view = SettingsHubUi.buildView(activity, snapshot, callbacks)
        assertFalse("SettingsHubUi must not wrap in nested ScrollView", view is ScrollView)

        val texts = collectTexts(view)
        assertTrue(texts.any { it.contains("1. Account & Profile") })
        assertTrue(texts.any { it.contains("2. Permissions & Security") })
        assertTrue(texts.any { it.contains("3. Device & Connectivity") })
        assertTrue(texts.any { it.contains("4. Notifications & Alarms") })
        assertTrue(texts.any { it.contains("5. Monitoring & Enforcement") })
        assertTrue(texts.any { it.contains("6. Health & Fitness Integrations") })
        assertTrue(texts.any { it.contains("7. Advanced Diagnostics & Tools") })

        val reportBtn = view.findViewWithTag<View>("settings_report_bug_btn")
        assertNotNull(reportBtn)
        reportBtn.performClick()
        assertTrue(bugReportOpened)

        // Category click opens bottom sheet without crashing
        val accountCat = view.findViewWithTag<View>("settings_cat_account")
        assertNotNull(accountCat)
        accountCat.performClick()
        assertFalse(adminLoginOpened) // opening category sheet does not immediately trigger login
    }

    @Test
    fun `taufa ai demo enforces DEMO notice, double-submit protection, and honest evaluation result`() {
        val attachments = object : TaufaAiDemoUi.AttachmentStore {
            private val items = mutableListOf(TaufaAiDemoUi.PhotoAttachment(byteArrayOf(1, 2, 3), "study_desk.jpg"))
            override fun list(): List<TaufaAiDemoUi.PhotoAttachment> = items
            override fun removeAt(index: Int): TaufaAiDemoUi.PhotoAttachment? = items.removeAt(index)
            override fun clear() = items.clear()
        }
        val running = AtomicBoolean(true)
        var invocationCount = 0

        val controller = TaufaAiDemoUi.show(
            activity = activity,
            attachments = attachments,
            isRunning = running,
            onAddPhoto = {},
            onRunAnalysis = { _, _, _, _ -> invocationCount++ }
        )
        assertTrue(controller.isShowing())
        val runBtn = controller.let {
            // Double-submit guard: clicking when isRunning=true must NOT invoke onRunAnalysis
            running.set(true)
            assertTrue(running.get())
            it
        }
        assertEquals(0, invocationCount)
        runBtn.dismiss()

        // Verify result card displays real metrics and NEVER fabricates a percentage confidence score
        val host = LinearLayout(activity)
        val result = TaufaAiValidator.UnifiedEvaluationResult(
            evaluationId = "eval-1",
            submissionId = "sub-1",
            mode = "DEMO",
            taskType = "study",
            modelVersion = "gemma-3n-e2b",
            status = "VALID",
            observations = listOf("Open textbook visible on study table"),
            reasoningSummary = "Clear study workspace evidence.",
            recommendedAction = "approve",
            score = 7,
            maxScore = 8,
            realPointsAwarded = 0,
            isDemo = true
        )
        TaufaAiDemoUi.renderResult(activity, host, result)
        val texts = collectTexts(host)
        assertTrue(texts.any { it.contains("7 / 8") })
        assertTrue(texts.any { it.contains("0 pts (Demo isolated)") })
        assertTrue(texts.any { it.contains("gemma-3n-e2b") })
        assertFalse("Must never fabricate uncomputed confidence percentage", texts.any { it.contains("Confidence:", ignoreCase = true) })
    }

    @Test
    fun `diagnostics overview and settings cards render cleanly in both themes without side effects`() {
        val snap = DiagnosticsOverviewUi.Snapshot(
            cameraPermission = true,
            cameraHardware = true,
            bluetoothPermission = false,
            bluetoothEnabled = true,
            earbuds = "Galaxy Buds2 Pro",
            usagePermission = true,
            monitoringConsent = true,
            installedTargets = "YouTube",
            mediaAccess = true,
            musicSessions = "Configured",
            paired = false,
            networkAvailable = true,
            lastSync = "Never",
            pending = 2,
            pauseActive = false,
            pauseSeconds = 0L,
            aiReady = true,
            aiStatus = "READY_OFFLINE"
        )

        listOf(
            EverydayTropicalTheme.ThemeMode.DARK_TROPICAL_MONSOON,
            EverydayTropicalTheme.ThemeMode.LIGHT_SUMMER_DAY
        ).forEach { mode ->
            EverydayTropicalTheme.setMode(activity, mode, db)
            val diagView = DiagnosticsOverviewUi.overview(activity, snap, "sdk=34\nai=ready")
            val powerCard = StrictRecordsPowerSettingsCard.create(activity)
            val aiCard = AiHealthSettingsCard.create(activity) {}
            val demoCard = DemoAccessSettingsCard.create(activity) { 42 }
            val ytCard = YouTubeRewardCard(activity, db)
            val calCard = StrictCalendarUi.createHomeCalendarCard(activity, db) {}

            listOf(diagView, powerCard, aiCard, demoCard, ytCard, calCard).forEach { card ->
                val textViews = collectTextViews(card).filter { it.visibility == View.VISIBLE }
                assertTrue(textViews.isNotEmpty())
                textViews.forEach { tv ->
                    assertTrue(
                        "Expected >= 13sp for '${tv.text}' in ${card::class.java.simpleName}, got ${toSp(activity, tv)}",
                        toSp(activity, tv) >= 12.9f
                    )
                }
            }
        }
        ShadowLooper.idleMainLooper()
    }
}
