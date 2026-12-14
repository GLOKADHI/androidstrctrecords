@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.Activity
import android.content.Context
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
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SwarmNavigationBudgetTest {

    private lateinit var activity: Activity
    private lateinit var context: Context

    @Before
    fun setUp() {
        activity = Robolectric.buildActivity(Activity::class.java).create().start().resume().get()
        context = activity.applicationContext
        ScreenStateCacheManager.shared.clearAll()
    }

    private class FakeTimerScheduler : NavigationLoadBudgetController.BudgetTimerScheduler {
        val scheduled = mutableListOf<Pair<Long, () -> Unit>>()
        var cancelledCount = 0

        override fun schedule(
            delayMs: Long,
            action: () -> Unit
        ): NavigationLoadBudgetController.BudgetCancellable {
            val entry = delayMs to action
            scheduled.add(entry)
            return NavigationLoadBudgetController.BudgetCancellable {
                cancelledCount++
                scheduled.remove(entry)
            }
        }

        fun fireAll() {
            val copy = scheduled.toList()
            scheduled.clear()
            copy.forEach { it.second.invoke() }
        }
    }

    @Test
    fun test15SecondBudgetTransitionsToDiagnosticAndRetryWithoutAbortingBackgroundWork() {
        var nowMs = 1_000L
        val scheduler = FakeTimerScheduler()
        val controller = NavigationLoadBudgetController(
            budgetMs = 15_000L,
            nowMsProvider = { nowMs },
            timerScheduler = scheduler
        )

        var retryCount = 0
        val snapshots = mutableListOf<NavigationLoadBudgetController.DestinationBudgetSnapshot>()
        val initial = controller.beginNavigation(
            destination = "DEVICES",
            hasCachedData = true,
            onRetry = { retryCount++ },
            onStateChanged = { snapshots.add(it) }
        )
        assertEquals(NavigationLoadBudgetController.LoadPhase.RENDERING_CACHED_REFRESHING, initial.phase)
        assertFalse(initial.freshDataArrived)
        assertEquals(15_000L, scheduler.scheduled.single().first)

        // Register a background-safe upload and a slow Firebase sync dependency
        controller.registerDependency(
            destination = "DEVICES",
            source = NavigationLoadBudgetController.DependencySource.LOCAL_AI,
            dependencyKey = "upload_and_ai_eval",
            description = "Background evidence upload & AI analysis",
            isBackgroundSafeTask = true
        )
        controller.registerDependency(
            destination = "DEVICES",
            source = NavigationLoadBudgetController.DependencySource.FIREBASE,
            dependencyKey = "firestore_sync",
            description = "Firestore profile sync",
            isBackgroundSafeTask = false
        )

        // Advance clock to 15,000 ms and fire the budget timer
        nowMs += 15_000L
        scheduler.fireAll()

        val timedOut = controller.getSnapshot("DEVICES")!!
        assertEquals(NavigationLoadBudgetController.LoadPhase.TIMED_OUT_WAITING_FOR_FIREBASE, timedOut.phase)
        assertFalse("Must never falsely claim fresh data loaded on timeout", timedOut.freshDataArrived)
        assertFalse(timedOut.phase.isSuccess)
        assertTrue(timedOut.canRetry)
        assertTrue(timedOut.diagnosticMessage.contains("TIMED_OUT_WAITING_FOR_FIREBASE"))
        assertEquals(1, timedOut.backgroundTasksRunningCount)
        assertEquals(0, controller.abortedBackgroundTaskCount())
        assertEquals(1, controller.activeBackgroundSafeTaskCount())

        // Retry resets UI budget while preserving active background-safe task
        nowMs += 500L
        val retried = controller.retryDestination("DEVICES")!!
        assertEquals(1, retryCount)
        assertEquals(NavigationLoadBudgetController.LoadPhase.RENDERING_CACHED_REFRESHING, retried.phase)
        assertEquals(1, controller.activeBackgroundSafeTaskCount())
        assertEquals(0, controller.abortedBackgroundTaskCount())
    }

    @Test
    fun testBackgroundOnlySlowTaskTransitionsToStillLoadingInBackgroundAndZeroFalseSuccess() {
        var nowMs = 5_000L
        val scheduler = FakeTimerScheduler()
        val controller = NavigationLoadBudgetController(
            budgetMs = 15_000L,
            nowMsProvider = { nowMs },
            timerScheduler = scheduler
        )

        val first = controller.beginNavigation("TRANSACTIONS", hasCachedData = false)
        assertEquals(NavigationLoadBudgetController.LoadPhase.RENDERING_SKELETON, first.phase)

        controller.registerDependency(
            destination = "TRANSACTIONS",
            source = NavigationLoadBudgetController.DependencySource.BACKEND_API,
            dependencyKey = "ledger_reconcile",
            description = "Ledger sync in background",
            isBackgroundSafeTask = true
        )

        nowMs += 15_000L
        scheduler.fireAll()

        val after15s = controller.getSnapshot("TRANSACTIONS")!!
        assertEquals(NavigationLoadBudgetController.LoadPhase.STILL_LOADING_IN_BACKGROUND, after15s.phase)
        assertFalse(after15s.freshDataArrived)
        assertFalse(after15s.phase.isSuccess)
        assertEquals(0, controller.abortedBackgroundTaskCount())

        // Navigating away disposes UI timer/listeners without aborting background-safe work
        controller.onNavigateAway("TRANSACTIONS")
        assertEquals(1, controller.activeBackgroundSafeTaskCount())
        assertEquals(0, controller.abortedBackgroundTaskCount())

        // Explicit failure never reports success
        controller.beginNavigation("ADMIN", hasCachedData = false)
        controller.registerDependency(
            destination = "ADMIN",
            source = NavigationLoadBudgetController.DependencySource.BACKEND_API,
            dependencyKey = "admin_probe",
            description = "Admin status"
        )
        val failed = controller.markDependencyFailed(
            destination = "ADMIN",
            dependencyKey = "admin_probe",
            source = NavigationLoadBudgetController.DependencySource.BACKEND_API,
            errorMessage = "HTTP 503"
        )!!
        assertEquals(NavigationLoadBudgetController.LoadPhase.LOAD_ERROR, failed.phase)
        assertFalse(failed.freshDataArrived)
        assertFalse(failed.phase.isSuccess)
        assertTrue(failed.canRetry)
    }

    @Test
    fun testInFlightRequestDeduplicationCoalescesConcurrentProbes() {
        var nowMs = 10_000L
        val executor = Executors.newFixedThreadPool(4)
        val deduplicator = InFlightRequestDeduplicator(
            nowMsProvider = { nowMs },
            defaultExecutor = executor
        )
        val executions = AtomicInteger(0)
        val gate = CountDownLatch(1)
        val done = CountDownLatch(5)
        val results = mutableListOf<String>()

        repeat(5) { idx ->
            deduplicator.executeAsync<String>(
                key = "probe:/api/ai_health/check",
                cooldownMs = 3_000L,
                onResult = { res ->
                    synchronized(results) {
                        results.add("${idx}:${res.getOrThrow()}")
                    }
                    done.countDown()
                }
            ) {
                executions.incrementAndGet()
                gate.await(2, TimeUnit.SECONDS)
                "CONNECTED_TAUFA"
            }
        }
        gate.countDown()
        assertTrue(done.await(5, TimeUnit.SECONDS))
        assertEquals("5 concurrent calls must coalesce into 1 execution", 1, executions.get())
        assertEquals(5, results.size)

        // Within cooldown window -> reuses cached value without executing block again
        val cooldownLatch = CountDownLatch(1)
        var cachedResult: String? = null
        deduplicator.executeAsync<String>(
            key = "probe:/api/ai_health/check",
            cooldownMs = 3_000L,
            onResult = {
                cachedResult = it.getOrNull()
                cooldownLatch.countDown()
            }
        ) {
            executions.incrementAndGet()
            "SHOULD_NOT_RUN"
        }
        assertTrue(cooldownLatch.await(2, TimeUnit.SECONDS))
        assertEquals("CONNECTED_TAUFA", cachedResult)
        assertEquals(1, executions.get())

        executor.shutdownNow()
    }

    @Test
    fun testPaginatedHistoryLoaderSlicesTwentyPerPageAndPreservesFilters() {
        val loader = PaginatedHistoryLoader<String>(pageSize = 20)
        val items = (1..55).map { idx ->
            if (idx % 2 == 0) "APPROVED_$idx" else "PENDING_$idx"
        }

        val page1 = loader.setSourceItems(items, filterKey = "ALL")
        assertEquals(20, page1.visibleItems.size)
        assertEquals(55, page1.totalFilteredCount)
        assertTrue(page1.hasMore)
        assertEquals(35, page1.remainingCount)

        val page2 = loader.loadMore()
        assertEquals(20, page2.newPageItems.size)
        assertEquals(40, page2.visibleItems.size)
        assertTrue(page2.hasMore)
        assertEquals(15, page2.remainingCount)

        val page3 = loader.loadMore()
        assertEquals(15, page3.newPageItems.size)
        assertEquals(55, page3.visibleItems.size)
        assertFalse(page3.hasMore)
        assertEquals(0, page3.remainingCount)

        // Filtering resets pagination cleanly to page 1 of filtered subset (27 approved items)
        val filtered = loader.applyFilter("APPROVED") { it.startsWith("APPROVED_") }
        assertEquals(27, filtered.totalFilteredCount)
        assertEquals(20, filtered.visibleItems.size)
        assertTrue(filtered.hasMore)
        assertEquals(7, filtered.remainingCount)
    }

    @Test
    fun testScreenStatePreservationAndUiCallbackDisposal() {
        val cache = ScreenStateCacheManager()
        var disposedCallbacks = 0
        cache.registerUiDisposable("DEVICES") { disposedCallbacks++ }
        cache.registerUiDisposable("DEVICES") { disposedCallbacks++ }

        cache.saveScreenState(
            destination = "DEVICES",
            scrollY = 480,
            primaryFilter = "FAILED",
            filterValues = mapOf("date" to "2026-12-11"),
            loadedPageCount = 3
        )
        cache.putCachedPayload("tab:DEVICES", "cached_snapshot", softTtlMs = 30_000L)

        // Navigating away disposes UI callbacks/timers while preserving scroll, filter & cache
        val disposed = cache.disposeUiCallbacksForDestination("DEVICES")
        assertEquals(2, disposed)
        assertEquals(2, disposedCallbacks)
        assertEquals(0, cache.activeDisposableCount("DEVICES"))

        val restored = cache.getScreenState("DEVICES")!!
        assertEquals(480, restored.scrollY)
        assertEquals("FAILED", restored.primaryFilter)
        assertEquals("2026-12-11", restored.filterValues["date"])
        assertEquals(3, restored.loadedPageCount)
        assertEquals("cached_snapshot", cache.getCachedPayload<String>("tab:DEVICES")?.payload)
    }

    @Test
    fun testImageDecodeOptimizerCalculatesPowerOfTwoSampleSize() {
        assertEquals(1, ImageDecodeOptimizer.calculateInSampleSize(320, 240, 320, 320))
        assertEquals(8, ImageDecodeOptimizer.calculateInSampleSize(4000, 3000, 320, 320))
        assertEquals(16, ImageDecodeOptimizer.calculateInSampleSize(6000, 6000, 320, 320))
        assertEquals(1, ImageDecodeOptimizer.calculateInSampleSize(0, 0, 320, 320))
    }

    @Test
    fun testDiagnosticsOverviewSurfacesTimeoutDiagnosticAndRetryWithoutFalseSuccess() {
        var retried = false
        val snap = DiagnosticsOverviewUi.Snapshot(
            cameraPermission = true,
            cameraHardware = true,
            bluetoothPermission = true,
            bluetoothEnabled = true,
            earbuds = "Buds",
            usagePermission = true,
            monitoringConsent = true,
            installedTargets = "YouTube",
            mediaAccess = true,
            musicSessions = "Active",
            paired = true,
            networkAvailable = true,
            lastSync = "2m ago",
            pending = 1,
            pauseActive = false,
            pauseSeconds = 0L,
            aiReady = false,
            aiStatus = "Checking...",
            backendChecking = true,
            backendReachable = null,
            backendResultSummary = "Checking backend...",
            aiChecking = true,
            budgetElapsedMs = 15_050L,
            budgetTimedOut = true,
            budgetPhaseLabel = "TIMED_OUT_WAITING_FOR_BACKEND_API — Backend slow; probes remain active",
            budgetDiagnosticDetails = "Slow dependency: BACKEND_API (/api/health)",
            onRetryTimedOut = { retried = true }
        )

        val view = DiagnosticsOverviewUi.buildCards(activity, snap, "sdk=33") {}
        val texts = collectAllTexts(view)
        assertTrue(texts.any { it.contains("TIMED_OUT_WAITING_FOR_BACKEND_API") })
        assertTrue(texts.any { it.contains("Retry Live Checks") })
        assertFalse("Must never falsely claim all capability checks passed", texts.any { it.contains("All 10 capability checks passed") })

        val retryBtn = findTextView(view, "Retry Live Checks")
        assertNotNull(retryBtn)
        retryBtn!!.performClick()
        assertTrue(retried)
    }

    @Test
    fun testEvidenceHistoryDialogAsyncSkeletonAndScrollHook() {
        val dlg = EvidenceHistoryDialog(activity)
        dlg.showAsync()
        val alert = ShadowAlertDialog.getLatestAlertDialog()
        assertNotNull(alert)
        val rootView = org.robolectric.Shadows.shadowOf(alert).view
        assertNotNull(rootView.findViewWithTag<View>("sr_loading_skeleton"))
        alert.dismiss()
        ShadowLooper.idleMainLooper()

        // Verify MainActivityNavBudgetHooks saves outgoing scroll and builds diagnostic banner
        val scrollView = ScrollView(activity)
        val container = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val snap = MainActivityNavBudgetHooks.onBeforeTabSwitch(
            context = activity,
            fromTab = "HOME",
            toTab = "DEVICES",
            scrollView = scrollView,
            hasCachedData = false
        )
        assertNotNull(snap)
        val banner = MainActivityNavBudgetHooks.attachLiveBudgetBanner(activity, container, "DEVICES") {}
        assertEquals("nav_budget_banner_DEVICES", banner.tag)
    }

    private fun collectAllTexts(root: View): List<String> {
        val out = mutableListOf<String>()
        if (root is TextView) out.add(root.text?.toString().orEmpty())
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                out.addAll(collectAllTexts(root.getChildAt(i)))
            }
        }
        return out
    }

    private fun findTextView(root: View, textMatch: String): TextView? {
        if (root is TextView && root.text?.toString() == textMatch) return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                findTextView(root.getChildAt(i), textMatch)?.let { return it }
            }
        }
        return null
    }
}
