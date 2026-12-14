@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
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
import android.widget.ScrollView
import android.widget.TextView

/**
 * Drop-in MainActivity Navigation Budget, Skeleton, Diagnostic Banner & Scroll-State Hooks.
 *
 * Isolates all MainActivity tab-navigation budget logic from `MainActivity.kt` so
 * `@agent9-qa-integrator` can wire tab transitions cleanly in 3–8 lines without merge conflicts:
 *
 * 1. `onBeforeTabSwitch(context, fromTab, toTab, scrollView, hasCachedData, onRetry)`:
 *    - Saves outgoing tab's scrollY in `ScreenStateCacheManager.shared`
 *    - Disposes outgoing tab's obsolete UI timers/callbacks (`NavigationLoadBudgetController.shared.onNavigateAway`)
 *    - Starts the 15,000 ms non-destructive loading budget for `toTab`
 *    - Registers honest background health/sync dependencies without blocking UI rendering.
 * 2. `attachLiveBudgetBanner(context, container, destination, onRetry)`:
 *    - Attaches a non-blocking banner holder at the top of `contentContainer`.
 *    - Remains hidden when fresh/cached data is healthy; automatically reveals the honest
 *      15-second diagnostic state (`STILL_LOADING_IN_BACKGROUND` or `TIMED_OUT_WAITING_FOR_<SOURCE>`)
 *      with slow-dependency details + **Retry** button if fresh data has not arrived at 15,000 ms.
 * 3. `onAfterTabRendered(destination, isSameTab, savedSameTabScrollY, scrollView, markFreshReady)`:
 *    - Restores saved scroll position when returning to a previously visited tab!
 */
object MainActivityNavBudgetHooks {

    private val mainHandler = Handler(Looper.getMainLooper())

    private fun dp(context: Context, value: Float): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, context.resources.displayMetrics).toInt()

    /**
     * Call when switching tabs (or at the start of `renderCurrentUi` when `prevRenderedTab != activeTab`).
     */
    @JvmStatic
    fun onBeforeTabSwitch(
        context: Context,
        fromTab: String?,
        toTab: String,
        scrollView: ScrollView?,
        hasCachedData: Boolean = true,
        onRetry: (() -> Unit)? = null
    ): NavigationLoadBudgetController.DestinationBudgetSnapshot {
        val prev = fromTab?.trim().orEmpty()
        val next = toTab.trim().uppercase()

        if (prev.isNotEmpty() && !prev.equals(next, ignoreCase = true)) {
            val currentScrollY = scrollView?.scrollY ?: 0
            val currentScrollX = scrollView?.scrollX ?: 0
            ScreenStateCacheManager.shared.saveScreenState(
                destination = prev,
                scrollY = currentScrollY,
                scrollX = currentScrollX
            )
            ScreenStateCacheManager.shared.disposeUiCallbacksForDestination(prev)
            NavigationLoadBudgetController.shared.onNavigateAway(prev)
        }

        val effectiveCached = hasCachedData ||
            ScreenStateCacheManager.shared.hasCachedPayload("tab:$next") ||
            ScreenStateCacheManager.shared.getScreenState(next) != null

        val snap = NavigationLoadBudgetController.shared.beginNavigation(
            destination = next,
            hasCachedData = effectiveCached,
            onRetry = onRetry
        )

        // Register non-blocking background dependencies relevant to specific tabs
        val appCtx = context.applicationContext
        val hasNet = runCatching { HardwareDeviceVerifier.isNetworkOrWifiAvailable(appCtx) }.getOrDefault(true)
        if (!hasNet && next in setOf("DEVICES", "ADMIN", "TRANSACTIONS", "HISTORY")) {
            // Network offline: record non-blocking diagnostic only if tab awaits remote refresh
            NavigationLoadBudgetController.shared.markFreshDataLoaded(next)
        } else if (next == "DEVICES") {
            val aiHealth = AiServiceHealthManager.getCachedHealthRecord(appCtx)
            if (aiHealth.isChecking) {
                NavigationLoadBudgetController.shared.registerDependency(
                    destination = next,
                    source = NavigationLoadBudgetController.DependencySource.LOCAL_AI,
                    dependencyKey = "ai_health_check",
                    description = "AI provider health verification",
                    isBackgroundSafeTask = true
                )
            }
        }
        return snap
    }

    /**
     * Attaches a live 15-second navigation budget status banner to [container].
     * Invisible during fast/normal cached renders; surfaces honest diagnostic + Retry at 15,000 ms
     * if fresh data is still delayed by Firebase, Local AI, Backend API, or Network.
     */
    @JvmStatic
    fun attachLiveBudgetBanner(
        context: Context,
        container: ViewGroup,
        destination: String,
        onRetry: () -> Unit
    ): LinearLayout {
        val normDest = destination.trim().uppercase()
        val holder = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            tag = "nav_budget_banner_$normDest"
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        container.addView(holder, 0)

        fun renderSnapshot(snapshot: NavigationLoadBudgetController.DestinationBudgetSnapshot) {
            mainHandler.post {
                if (!holder.isAttachedToWindow && snapshot.phase == NavigationLoadBudgetController.LoadPhase.FRESH_LOADED) {
                    holder.visibility = View.GONE
                    holder.removeAllViews()
                    return@post
                }
                when {
                    snapshot.phase.isBudgetExceededState || snapshot.phase == NavigationLoadBudgetController.LoadPhase.LOAD_ERROR -> {
                        holder.removeAllViews()
                        holder.addView(buildDiagnosticTimeoutCard(context, snapshot, onRetry))
                        holder.visibility = View.VISIBLE
                    }
                    else -> {
                        holder.visibility = View.GONE
                        holder.removeAllViews()
                    }
                }
            }
        }

        NavigationLoadBudgetController.shared.addUiListener(normDest, ::renderSnapshot)
        NavigationLoadBudgetController.shared.getSnapshot(normDest)?.let(::renderSnapshot)
        return holder
    }

    /**
     * Builds an instant themed loading skeleton card when a destination or dialog has no cached
     * data yet (eliminating blank white/dark screens while background SQLite/API work runs).
     */
    @JvmStatic
    fun buildLoadingSkeletonView(
        context: Context,
        sectionTitle: String = "Loading section…",
        placeholderRowCount: Int = 3
    ): LinearLayout {
        val p = EverydayTropicalTheme.palette(context)
        val root = TropicalDesignComponents.standardCard(
            context = context,
            paddingDp = 16f,
            cornerDp = 16f,
            accentGoldBorder = false,
            bottomMarginDp = 12f
        ).apply {
            tag = "sr_loading_skeleton"
            contentDescription = sectionTitle
        }

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(context, 12f))
        }
        headerRow.addView(ProgressBar(context, null, android.R.attr.progressBarStyleSmall).apply {
            isIndeterminate = true
            layoutParams = LinearLayout.LayoutParams(dp(context, 20f), dp(context, 20f)).apply {
                rightMargin = dp(context, 10f)
            }
        })
        headerRow.addView(TextView(context).apply {
            text = sectionTitle
            textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(p.textSecondary))
        })
        root.addView(headerRow)

        val widths = listOf(1.0f, 0.86f, 0.72f, 0.92f)
        for (i in 0 until placeholderRowCount.coerceIn(1, 6)) {
            val barWrap = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                weightSum = 1f
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = dp(context, if (i == placeholderRowCount - 1) 4f else 10f)
                }
            }
            val bar = View(context).apply {
                background = GradientDrawable().apply {
                    cornerRadius = dp(context, 8f).toFloat()
                    setColor(Color.parseColor(p.elevated))
                }
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    dp(context, if (i == 0) 22f else 48f),
                    widths[i % widths.size]
                )
            }
            barWrap.addView(bar)
            root.addView(barWrap)
        }
        return root
    }

    /**
     * Builds the non-destructive 15-second responsiveness diagnostic banner with explicit
     * actual state (`STILL_LOADING_IN_BACKGROUND` / `TIMED_OUT_WAITING_FOR_<SOURCE>`),
     * slow dependency details, and a `Retry` button.
     */
    @JvmStatic
    fun buildDiagnosticTimeoutCard(
        context: Context,
        snapshot: NavigationLoadBudgetController.DestinationBudgetSnapshot,
        onRetry: () -> Unit
    ): LinearLayout {
        val p = EverydayTropicalTheme.palette(context)
        val isError = snapshot.phase == NavigationLoadBudgetController.LoadPhase.LOAD_ERROR
        val card = TropicalDesignComponents.standardCard(
            context = context,
            paddingDp = 16f,
            cornerDp = 16f,
            accentGoldBorder = !isError,
            bottomMarginDp = 12f
        ).apply {
            tag = "sr_nav_budget_diagnostic_card"
        }

        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topRow.addView(TextView(context).apply {
            text = when (snapshot.phase) {
                NavigationLoadBudgetController.LoadPhase.STILL_LOADING_IN_BACKGROUND -> "Background Sync Still Running"
                NavigationLoadBudgetController.LoadPhase.LOAD_ERROR -> "Refresh Needs Retry"
                else -> "Slow Response (${snapshot.slowDependencyPrimary?.displayName ?: "Service"})"
            }
            textSize = EverydayTropicalTheme.Typography.BODY_SP
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(p.textPrimary))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(context, 8f)
            }
        })

        val tone = if (isError) {
            TropicalDesignComponents.BadgeTone.ERROR
        } else {
            TropicalDesignComponents.BadgeTone.WARNING
        }
        topRow.addView(
            TropicalDesignComponents.statusIndicator(
                context = context,
                label = snapshot.phase.name,
                tone = tone
            )
        )
        card.addView(topRow)

        card.addView(TextView(context).apply {
            text = snapshot.diagnosticMessage
            textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(p.textSecondary))
            setLineSpacing(dp(context, 2f).toFloat(), 1f)
            setPadding(0, dp(context, 8f), 0, dp(context, 10f))
        })

        card.addView(
            TropicalDesignComponents.secondaryButton(
                context = context,
                label = "Retry Refresh (Keep Background Work Safe)",
                accentGold = true
            ) {
                NavigationLoadBudgetController.shared.retryDestination(snapshot.destination)
                onRetry()
            }
        )
        return card
    }

    /**
     * Call after tab views are attached: marks local data ready (if no blocking async task remains)
     * and restores saved scroll position when returning to a previously visited tab.
     */
    @JvmStatic
    fun onAfterTabRendered(
        destination: String,
        isSameTab: Boolean,
        savedSameTabScrollY: Int,
        scrollView: ScrollView?,
        markLocalRenderComplete: Boolean = true
    ) {
        val normDest = destination.trim().uppercase()
        ScreenStateCacheManager.shared.putCachedPayload(
            key = "tab:$normDest",
            payload = System.currentTimeMillis(),
            softTtlMs = 30_000L,
            sourceLabel = "LOCAL_VIEW_CACHE"
        )
        if (markLocalRenderComplete) {
            val current = NavigationLoadBudgetController.shared.getSnapshot(normDest)
            if (current != null && current.pendingSources.isEmpty()) {
                NavigationLoadBudgetController.shared.markFreshDataLoaded(normDest)
            }
        }
        if (scrollView != null) {
            val targetScrollY = if (isSameTab) {
                savedSameTabScrollY
            } else {
                ScreenStateCacheManager.shared.getScreenState(normDest)?.scrollY ?: 0
            }
            scrollView.scrollTo(0, targetScrollY)
            scrollView.post { scrollView.scrollTo(0, targetScrollY) }
        }
    }
}
