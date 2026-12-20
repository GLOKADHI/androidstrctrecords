@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Upgraded StrictRecords Rewards Dashboard & Coins Marketplace UI.
 *
 * Preserves the EverydayIsUseful-inspired tropical visual identity (Summer Day Light Mode
 * & Tropical Monsoon Dark Mode) while enforcing high foreground legibility:
 * - Near-opaque warm/deep-forest card surfaces so botanical art stays visible in margins
 *   without bleeding behind text-heavy content.
 * - Scalable Android SP typography scale (25sp page title, 20sp section headings,
 *   17.5sp card titles, 26–32sp balances, 14.5–15.5sp body/secondary, >=13sp metadata).
 * - Generous spacing, vertical stacking on narrow screens or increased font scales,
 *   >=48dp touch targets, and natural text wrapping throughout.
 */
object RewardsDashboardUi {

    private val T = RewardsDashboardComponents.Typography

    data class Snapshot(
        val statusLabel: String,
        val displayDate: String,
        val verifiedScore: Int,
        val coinsHero: RewardsDashboardState.CoinsHeroState,
        val products: List<RewardsDashboardState.MarketplaceProductItem>,
        val purchases: List<RewardsDashboardState.PurchasedPackageItem>,
        val coinHistory: List<RewardsDashboardState.CoinTransactionItem>,
        val rewardEligibility: RewardsDashboardState.RewardEligibilityState,
        val gymMode: RewardsDashboardState.GymModeSummaryState,
        val gymTiming: GymModeRules.GymTiming,
        val activeGymSession: GymModeRules.GymModeSession?,
        val todayGymActivityId: String,
        val targetGymActivity: DisciplineScoringRules.ScheduledActivityItem?,
        val pointActivity: List<RewardsDashboardState.PointActivityItem>,
        val permissions: RewardsDashboardState.PermissionsEnforcementState,
        val rewardPath: RewardsDashboardState.RewardPathState,
        val todayIsoDate: String,
        val youtubePolicy: YouTubeRewardManager.AuthoritativeYouTubePolicy?,
        val youtubePolicyState: YouTubeRewardManager.PolicySyncState
    )

    data class Callbacks(
        val onOpenNotifications: () -> Unit = {},
        val onOpenProfile: () -> Unit = {},
        val onOpenFullPointsHistory: () -> Unit = {},
        val onOpenEventAudit: (JSONObject) -> Unit = {},
        val onChooseMonitoredApps: () -> Unit = {},
        val onOpenEnforcementSettings: (Boolean) -> Unit = {},
        val onShowGymProof: (DisciplineScoringRules.ScheduledActivityItem?) -> Unit = {},
        val onActivateGymMode: (String, (GymModeRules.ActivationResult) -> Unit) -> Unit = { _, _ -> },
        val onDeactivateGymModeEarly: () -> Unit = {},
        val onAttachDailyGymDecision: (LinearLayout, String) -> Unit = { _, _ -> },
        val onTestAppAccess: (String, Boolean) -> Unit = { _, _ -> },
        val onRequestRefresh: () -> Unit = {},
        val onPurchaseProduct: (RewardsDashboardState.MarketplaceProductItem, (JSONObject) -> Unit) -> Unit = { _, _ -> },
        val onRefundPurchase: (RewardsDashboardState.PurchasedPackageItem, (JSONObject) -> Unit) -> Unit = { _, _ -> },
        val onRefreshMarketplace: ((JSONObject) -> Unit) -> Unit = {},
        val onRefreshYouTubePolicy: ((YouTubeRewardManager.AuthoritativeYouTubePolicy?, YouTubeRewardManager.PolicySyncState) -> Unit) -> Unit = {},
        val onClaimYouTubeReward: (Boolean, YouTubeRewardManager.AuthoritativeYouTubePolicy?, YouTubeRewardManager.PolicySyncState) -> Unit = { _, _, _ -> },
        val onOpenYouTubeApp: () -> Unit = {},
        val onShowReceipt: ((RewardsDashboardState.GymHeartReceiptItem) -> Unit)? = null,
        val nowMsProvider: () -> Long = { System.currentTimeMillis() },
        val autoLiveRefresh: Boolean = true
    )

    /**
     * Builds the full live Rewards dashboard bound to [StrictRecordsLocalDb],
     * [CoinsMarketplaceManager], [YouTubeRewardManager], and existing MainActivity callbacks.
     */
    fun createLiveView(
        context: Context,
        db: StrictRecordsLocalDb,
        st: JSONObject,
        score: Int,
        isAdminMode: Boolean,
        isDevMode: Boolean,
        callbacks: Callbacks
    ): View {
        val snapshot = captureSnapshot(context, db, st, score, isAdminMode, isDevMode)
        val liveCallbacks = bindLiveCallbacks(context, db, callbacks)
        return createView(context, snapshot, liveCallbacks)
    }

    fun bindLiveCallbacks(
        context: Context,
        db: StrictRecordsLocalDb,
        callbacks: Callbacks
    ): Callbacks {
        return callbacks.copy(
            onPurchaseProduct = { product, done ->
                CoinsMarketplaceManager.purchaseProductAsync(context, product.productId) { ok, msg, res ->
                    val payload = res?.let { JSONObject(it.toString()) } ?: JSONObject()
                    payload.put("success", ok)
                    payload.put("message", msg)
                    done(payload)
                }
            },
            onRefundPurchase = { pkg, done ->
                CoinsMarketplaceManager.refundPurchaseAsync(context, pkg.purchaseId) { ok, msg ->
                    done(JSONObject().put("success", ok).put("message", msg))
                }
            },
            onRefreshMarketplace = { done ->
                CoinsMarketplaceManager.fetchOverviewAsync(context) { res ->
                    done(res)
                }
            },
            onRefreshYouTubePolicy = { done ->
                YouTubeRewardManager.fetchPolicy(context) { result ->
                    done(
                        result.getOrNull() ?: YouTubeRewardManager.cachedPolicy,
                        YouTubeRewardManager.currentPolicyState
                    )
                }
            },
            onClaimYouTubeReward = { isScheduled, policy, state ->
                YouTubeRewardClaimBottomSheet(context, isScheduled, policy, state) {
                    callbacks.onRequestRefresh()
                }.show()
            },
            onOpenYouTubeApp = {
                try {
                    val launch = context.packageManager.getLaunchIntentForPackage("com.google.android.youtube")
                    if (launch != null) {
                        context.startActivity(launch)
                    } else {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://m.youtube.com")))
                    }
                } catch (_: Exception) {
                }
            },
            nowMsProvider = { db.authoritativeNowMs() }
        )
    }

    /**
     * Captures a pure [Snapshot] from local DB & cached managers without blocking the UI thread.
     */
    fun captureSnapshot(
        context: Context,
        db: StrictRecordsLocalDb,
        st: JSONObject,
        score: Int,
        isAdminMode: Boolean,
        isDevMode: Boolean
    ): Snapshot {
        db.checkGymModeWeeklyReset()
        val nowMs = db.authoritativeNowMs()
        val tz = db.scheduleTimezone()
        val today = db.nowDate()
        val verifiedScore = st.optInt("verified_points", score).coerceIn(0, 100)

        // Coins & Marketplace (cached snapshot; live refresh kicks in asynchronously)
        val cachedOverview = CoinsMarketplaceManager.getCachedOverview(context)
        val wallet = CoinsMarketplaceManager.CoinWallet.fromJson(cachedOverview.optJSONObject("wallet"))
        val syncState = RewardsDashboardState.resolveMarketplaceSyncState(
            isFetching = false,
            overview = cachedOverview,
            lastFetchSucceeded = null
        )
        val coinHistory = RewardsDashboardState.extractCoinHistory(cachedOverview)
        val coinsHero = RewardsDashboardState.buildCoinsHeroState(wallet, syncState, coinHistory.size)
        val products = RewardsDashboardState.extractMarketplaceProducts(
            cachedOverview,
            wallet,
            isOffline = syncState == RewardsDashboardState.MarketplaceSyncState.OFFLINE
        )
        val purchases = RewardsDashboardState.extractPurchasedPackages(cachedOverview)

        // YouTube Reward Eligibility
        val ytPolicy = YouTubeRewardManager.cachedPolicy
        val ytState = YouTubeRewardManager.currentPolicyState
        val ytActive = YouTubeRewardManager.isYouTubeActive(context)
        val ytRem = YouTubeRewardManager.remainingSeconds(context)
        val ytReqScore = DisciplineScoringRules.CONFIGURED_RESTRICTED_APPS
            .firstOrNull { it.displayName == "YouTube" }?.requiredScore ?: 80
        val rewardEligibility = RewardsDashboardState.buildRewardEligibilityState(
            policy = ytPolicy,
            policyState = ytState,
            isYouTubeActive = ytActive,
            activeRemainingSeconds = ytRem,
            fallbackVerifiedScore = verifiedScore,
            fallbackRequiredScore = ytReqScore
        )

        // Gym Mode
        val heartInv = db.getGymHeartInventory()
        val lives = db.getGymModeLives()
        val hearts = heartInv.totalAvailableHearts
        val cachedReceipts = CoinsMarketplaceManager.getReceiptHistory(context)
        val heartReceipts = RewardsDashboardState.extractGymHeartReceipts(cachedOverview, cachedReceipts)
        val activeGymSession = db.getGymModeActiveSession(nowMs)
        val isMusicActive = GymModeRules.isMusicAccessActive(nowMs, activeGymSession)
        val (gymPlanned, gymPlanReason) = db.isLocalGymPlannedForDate(today)
        val previouslyActivated = db.getPreviouslyActivatedGymIds(today)
        val targetGym = db.getActiveOrTargetGymActivity(nowMs)
        val todayGymSetup = db.getDailyGymSetup(today)
        val gymTime = targetGym?.scheduledTime ?: todayGymSetup?.plannedStartTime ?: "18:00"
        val gymTiming = GymModeRules.calculateTiming(gymTime, today, tz)
        val todayGymActId = targetGym?.activityId ?: db.ensureGymOccurrence(today)
        val isAlreadyUsed = previouslyActivated.contains(todayGymActId)
        val gymSyncStatus = db.getGymModeSyncStatus(today)
        val nextResetMs = GymModeRules.calculateNextWeeklyResetMs(nowMs, tz)
        val nextResetLabel = SimpleDateFormat("EEE, MMM d", Locale.US).apply {
            timeZone = TimeZone.getTimeZone(tz)
        }.format(Date(nextResetMs))
        val gymHeartLedger = try {
            RewardsDashboardState.formatHeartHistory(db.getGymHeartLedger(), maxItems = 10)
        } catch (_: Exception) {
            emptyList()
        }
        val selectedGymTitle = targetGym?.title?.trim().orEmpty().ifBlank {
            if (gymPlanned) "Scheduled Gym Workout ($gymTime)" else ""
        }
        val gymMode = RewardsDashboardState.buildGymModeState(
            nowMs = nowMs,
            timing = gymTiming,
            isPlannedToday = gymPlanned,
            planReason = gymPlanReason,
            activeSession = activeGymSession,
            isMusicActive = isMusicActive,
            isAlreadyUsedToday = isAlreadyUsed,
            heartsRemaining = hearts,
            livesRemaining = lives,
            syncStatus = gymSyncStatus,
            nextResetLabel = nextResetLabel,
            selectedActivityTitle = selectedGymTitle,
            heartHistory = gymHeartLedger,
            weeklyFreeHearts = heartInv.remainingWeeklyHearts,
            availablePurchasedHearts = heartInv.availablePurchasedHearts,
            receipts = heartReceipts
        )

        // Today's Point Activity (fetch up to 20 so repetitive entries can group cleanly)
        val events = db.getScoreEvents(today, isDevMode)
        val pointActivity = RewardsDashboardState.extractPointActivity(events, maxItems = 20)

        // Permissions & Enforcement
        val hasUsage = TargetAppMonitoringPolicy.canReadUsage(context)
        val monitoringSummary = TargetAppMonitoringPolicy.monitoringStatus(context)
        val accEnabled = HardwareDeviceVerifier.isAccessibilityServiceEnabled(context, StrictAccessibilityService::class.java)
        val accConnected = StrictAccessibilityService.activeInstance != null
        val graceStatus = AccessibilityGraceManager.getUiStatus(context)
        val permissions = RewardsDashboardState.buildPermissionsEnforcementState(
            hasUsageAccess = hasUsage,
            monitoringSummary = monitoringSummary,
            accessibilityEnabled = accEnabled,
            accessibilityConnected = accConnected,
            graceStatus = graceStatus
        )

        // Reward Path / Next Unlock
        val remoteLocks = db.getRemoteAppLocks()
        val eduActive = db.isEducationalUnlockActive()
        val gymMusicAllowed = db.isGymModeMusicAllowed()
        val privileges = DisciplineScoringRules.CONFIGURED_RESTRICTED_APPS
            .distinctBy { it.displayName }
            .sortedBy { it.requiredScore }
            .map { app ->
                val dec = DisciplineScoringRules.evaluateRestrictionDecision(
                    score = verifiedScore,
                    packageNameOrApp = app.displayName,
                    appLocks = remoteLocks,
                    isEducationalUnlockActive = eduActive && app.displayName == "YouTube",
                    isGymModeActive = gymMusicAllowed
                )
                RewardsDashboardState.PrivilegeUnlockEntry(
                    appName = app.displayName,
                    requiredScore = app.requiredScore,
                    unlocked = !dec.isRestricted,
                    reason = dec.reason
                )
            }
        val rewardPath = RewardsDashboardState.buildRewardPathState(verifiedScore, privileges)

        val statusLabel = when {
            isAdminMode -> "Admin Active"
            isDevMode -> "Dev Active"
            else -> "StrictRecords Active"
        }

        return Snapshot(
            statusLabel = statusLabel,
            displayDate = RewardsDashboardState.formatDisplayDate(today, tz),
            verifiedScore = verifiedScore,
            coinsHero = coinsHero,
            products = products,
            purchases = purchases,
            coinHistory = coinHistory,
            rewardEligibility = rewardEligibility,
            gymMode = gymMode,
            gymTiming = gymTiming,
            activeGymSession = activeGymSession,
            todayGymActivityId = todayGymActId,
            targetGymActivity = targetGym,
            pointActivity = pointActivity,
            permissions = permissions,
            rewardPath = rewardPath,
            todayIsoDate = today,
            youtubePolicy = ytPolicy,
            youtubePolicyState = ytState
        )
    }

    /**
     * Pure view renderer accepting a [Snapshot] and [Callbacks].
     * Safe for direct invocation in Robolectric tests across light/dark modes, screen widths,
     * and Android font scales.
     */
    fun createView(
        context: Context,
        initialSnapshot: Snapshot,
        callbacks: Callbacks = Callbacks()
    ): View {
        val pal = EverydayTropicalTheme.palette(context)
        val compact = context.resources.configuration.screenWidthDp in 1..360
        val stackVertically = RewardsDashboardComponents.shouldStackVertically(context, compact)
        val uiHandler = Handler(Looper.getMainLooper())

        var currentSnapshot = initialSnapshot
        var marketplaceFetching = false
        val purchaseInFlightIds = mutableSetOf<String>()
        var ytExpanded = false
        var gymExpanded = false
        var gymHeartHistoryExpanded = false
        var permissionsTechExpanded = false
        val expandedActivityGroups = mutableSetOf<String>()
        var activeTicker: Runnable? = null

        val root = object : LinearLayout(context) {
            override fun onDetachedFromWindow() {
                super.onDetachedFromWindow()
                activeTicker?.let { uiHandler.removeCallbacks(it) }
                activeTicker = null
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            tag = "rewards_dashboard_root"
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            // Subtle uniform veil in dark mode keeps foliage calm around cards without hiding artwork
            if (!pal.isLight) {
                setBackgroundColor(Color.parseColor("#4206120D"))
            }
            val sidePad = RewardsDashboardComponents.dp(context, if (compact) 4f else 6f)
            setPadding(sidePad, RewardsDashboardComponents.dp(context, 4f), sidePad, RewardsDashboardComponents.dp(context, 16f))
        }

        // Dynamic section hosts so async updates or expand/collapse toggles rebuild only their own section
        val coinsHeroHost = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val marketplaceHost = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val eligibilityHost = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val gymHost = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val activityHost = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val permissionsHost = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

        var ytCountdownTv: TextView? = null
        var gymCountdownTv: TextView? = null
        var ytStartElapsedMs = SystemClock.elapsedRealtime()
        var ytStartRemainingSec = initialSnapshot.rewardEligibility.activeRemainingSeconds

        var renderCoinsHeroAndMarketplace: () -> Unit = {}
        var renderEligibility: () -> Unit = {}
        var renderGym: () -> Unit = {}
        var renderActivity: () -> Unit = {}
        var renderPermissions: () -> Unit = {}

        fun applyOverviewUpdate(ov: JSONObject) {
            val ok = ov.optBoolean("success", false)
            val wallet = CoinsMarketplaceManager.CoinWallet.fromJson(ov.optJSONObject("wallet"))
            val st = RewardsDashboardState.resolveMarketplaceSyncState(false, ov, ok)
            val hist = RewardsDashboardState.extractCoinHistory(ov)
            val nextHero = RewardsDashboardState.buildCoinsHeroState(wallet, st, hist.size)
            val nextProds = RewardsDashboardState.extractMarketplaceProducts(
                ov,
                wallet,
                isOffline = st == RewardsDashboardState.MarketplaceSyncState.OFFLINE
            )
            val nextPurchases = RewardsDashboardState.extractPurchasedPackages(ov)
            val cachedReceipts = runCatching { CoinsMarketplaceManager.getReceiptHistory(context) }.getOrDefault(emptyList())
            val nextReceipts = RewardsDashboardState.extractGymHeartReceipts(ov, cachedReceipts)
            val ghObj = ov.optJSONObject("gym_hearts")
            val nextGymMode = if (ghObj != null) {
                val inv = CoinsMarketplaceManager.GymHeartInventory.fromJson(ghObj)
                val nextSummaryText = if (inv.availablePurchasedHearts > 0) {
                    "${inv.remainingWeeklyHearts}/${currentSnapshot.gymMode.weeklyMaxHearts} weekly free + ${inv.availablePurchasedHearts} purchased (${inv.totalAvailableHearts} total)"
                } else {
                    "${inv.totalAvailableHearts} of ${currentSnapshot.gymMode.weeklyMaxHearts} hearts remaining"
                }
                currentSnapshot.gymMode.copy(
                    heartsRemaining = inv.totalAvailableHearts,
                    livesRemaining = inv.totalAvailableHearts,
                    weeklyFreeHearts = inv.remainingWeeklyHearts,
                    availablePurchasedHearts = inv.availablePurchasedHearts,
                    totalAvailableHearts = inv.totalAvailableHearts,
                    heartsSummaryText = nextSummaryText,
                    receipts = nextReceipts
                )
            } else if (nextReceipts.isNotEmpty()) {
                currentSnapshot.gymMode.copy(receipts = nextReceipts)
            } else {
                currentSnapshot.gymMode
            }
            currentSnapshot = currentSnapshot.copy(
                coinsHero = nextHero,
                products = nextProds,
                purchases = nextPurchases,
                coinHistory = hist,
                gymMode = nextGymMode
            )
        }

        fun applyPurchaseAck(prod: RewardsDashboardState.MarketplaceProductItem, res: JSONObject) {
            val resWallet = res.optJSONObject("wallet")?.let { CoinsMarketplaceManager.CoinWallet.fromJson(it) }
            val currentHero = currentSnapshot.coinsHero
            val updatedHero = if (resWallet != null) {
                RewardsDashboardState.buildCoinsHeroState(
                    resWallet,
                    RewardsDashboardState.MarketplaceSyncState.SYNCED,
                    currentHero.historyCount + 1
                )
            } else {
                currentHero
            }
            val ghObj = res.optJSONObject("gym_hearts")
                ?: res.optJSONObject("receipt")?.optJSONObject("balance_after")
            val updatedReceipts = buildList {
                val rObj = res.optJSONObject("receipt")
                if (rObj != null) {
                    addAll(RewardsDashboardState.extractGymHeartReceipts(null, listOf(rObj)))
                }
                addAll(currentSnapshot.gymMode.receipts)
            }.distinctBy { it.purchaseId.ifBlank { "${it.txId}:${it.purchasedAtLabel}" } }

            val updatedGym = if (ghObj != null) {
                val inv = CoinsMarketplaceManager.GymHeartInventory.fromJson(ghObj)
                val summary = if (inv.availablePurchasedHearts > 0) {
                    "${inv.remainingWeeklyHearts}/${currentSnapshot.gymMode.weeklyMaxHearts} weekly free + ${inv.availablePurchasedHearts} purchased (${inv.totalAvailableHearts} total)"
                } else {
                    "${inv.totalAvailableHearts} of ${currentSnapshot.gymMode.weeklyMaxHearts} hearts remaining"
                }
                currentSnapshot.gymMode.copy(
                    heartsRemaining = inv.totalAvailableHearts,
                    livesRemaining = inv.totalAvailableHearts,
                    weeklyFreeHearts = inv.remainingWeeklyHearts,
                    availablePurchasedHearts = inv.availablePurchasedHearts,
                    totalAvailableHearts = inv.totalAvailableHearts,
                    heartsSummaryText = summary,
                    receipts = updatedReceipts
                )
            } else if (prod.kind == RewardsDashboardState.ProductKind.GYM_HEART) {
                val newPurchased = currentSnapshot.gymMode.availablePurchasedHearts + prod.quantityGranted
                val newTotal = currentSnapshot.gymMode.weeklyFreeHearts + newPurchased
                currentSnapshot.gymMode.copy(
                    heartsRemaining = newTotal,
                    livesRemaining = newTotal,
                    availablePurchasedHearts = newPurchased,
                    totalAvailableHearts = newTotal,
                    heartsSummaryText = "${currentSnapshot.gymMode.weeklyFreeHearts}/${currentSnapshot.gymMode.weeklyMaxHearts} weekly free + $newPurchased purchased ($newTotal total)",
                    receipts = updatedReceipts
                )
            } else {
                currentSnapshot.gymMode
            }
            val updatedProds = currentSnapshot.products.map { item ->
                val newCoins = updatedHero.availableCoins
                if (updatedHero.hasCoinDebt) {
                    item.copy(canPurchase = false, unavailableReason = "Clear ${updatedHero.coinDebt} Coin debt first")
                } else if (newCoins < item.priceCoins) {
                    val miss = item.priceCoins - newCoins
                    item.copy(canPurchase = false, unavailableReason = "Need $miss more ${if (miss == 1) "Coin" else "Coins"}")
                } else {
                    item.copy(canPurchase = true, unavailableReason = null)
                }
            }
            currentSnapshot = currentSnapshot.copy(
                coinsHero = updatedHero,
                products = updatedProds,
                gymMode = updatedGym
            )
        }

        renderCoinsHeroAndMarketplace = {
            coinsHeroHost.removeAllViews()
            coinsHeroHost.addView(
                buildCoinsHeroSection(context, pal, compact, currentSnapshot.coinsHero) {
                    RewardsDashboardComponents.showCoinHistoryModal(context, currentSnapshot.coinsHero, currentSnapshot.coinHistory)
                }
            )

            marketplaceHost.removeAllViews()
            marketplaceHost.addView(
                buildMarketplaceSection(
                    context = context,
                    pal = pal,
                    compact = compact,
                    stackVertically = stackVertically,
                    hero = currentSnapshot.coinsHero,
                    gymMode = currentSnapshot.gymMode,
                    products = currentSnapshot.products,
                    purchases = currentSnapshot.purchases,
                    purchaseInFlightIds = purchaseInFlightIds,
                    onRefresh = {
                        if (!marketplaceFetching) {
                            marketplaceFetching = true
                            val syncing = currentSnapshot.coinsHero.copy(
                                syncState = RewardsDashboardState.MarketplaceSyncState.SYNCING
                            )
                            currentSnapshot = currentSnapshot.copy(coinsHero = syncing)
                            renderCoinsHeroAndMarketplace()
                            callbacks.onRefreshMarketplace { ov ->
                                uiHandler.post {
                                    marketplaceFetching = false
                                    applyOverviewUpdate(ov)
                                    renderCoinsHeroAndMarketplace()
                                    renderGym()
                                }
                            }
                        }
                    },
                    onPurchase = { prod, afterSuccess ->
                        if (purchaseInFlightIds.contains(prod.productId) || CoinsMarketplaceManager.isPurchaseInFlight(prod.productId)) {
                            return@buildMarketplaceSection
                        }
                        confirmAndPurchase(
                            context = context,
                            product = prod,
                            callbacks = callbacks,
                            onPurchaseStarted = {
                                purchaseInFlightIds.add(prod.productId)
                                renderCoinsHeroAndMarketplace()
                            },
                            onPurchaseFinished = { ok, res ->
                                purchaseInFlightIds.remove(prod.productId)
                                if (ok) {
                                    applyPurchaseAck(prod, res)
                                    afterSuccess()
                                    renderCoinsHeroAndMarketplace()
                                    renderGym()
                                    callbacks.onRequestRefresh()
                                } else {
                                    renderCoinsHeroAndMarketplace()
                                }
                            }
                        )
                    },
                    onRefund = { pkg, afterSuccess ->
                        confirmAndRefund(context, pkg, callbacks) {
                            afterSuccess()
                            callbacks.onRequestRefresh()
                        }
                    }
                )
            )
        }

        renderEligibility = {
            eligibilityHost.removeAllViews()
            ytCountdownTv = null
            eligibilityHost.addView(
                buildRewardEligibilitySection(
                    context = context,
                    pal = pal,
                    compact = compact,
                    state = currentSnapshot.rewardEligibility,
                    detailsExpanded = ytExpanded,
                    onToggleDetails = {
                        ytExpanded = !ytExpanded
                        renderEligibility()
                    },
                    onRefresh = {
                        val syncingState = RewardsDashboardState.buildRewardEligibilityState(
                            policy = currentSnapshot.youtubePolicy,
                            policyState = YouTubeRewardManager.PolicySyncState.POLICY_SYNCING,
                            isYouTubeActive = currentSnapshot.rewardEligibility.isActiveNow,
                            activeRemainingSeconds = currentSnapshot.rewardEligibility.activeRemainingSeconds,
                            fallbackVerifiedScore = currentSnapshot.verifiedScore
                        )
                        currentSnapshot = currentSnapshot.copy(rewardEligibility = syncingState)
                        renderEligibility()
                        callbacks.onRefreshYouTubePolicy { policy, st ->
                            uiHandler.post {
                                val rem = policy?.activeEntitlement?.remainingSeconds ?: 0
                                val active = rem > 0
                                ytStartElapsedMs = SystemClock.elapsedRealtime()
                                ytStartRemainingSec = rem
                                currentSnapshot = currentSnapshot.copy(
                                    youtubePolicy = policy,
                                    youtubePolicyState = st,
                                    rewardEligibility = RewardsDashboardState.buildRewardEligibilityState(
                                        policy = policy,
                                        policyState = st,
                                        isYouTubeActive = active,
                                        activeRemainingSeconds = rem,
                                        fallbackVerifiedScore = currentSnapshot.verifiedScore
                                    )
                                )
                                renderEligibility()
                            }
                        }
                    },
                    onClaimScheduled = {
                        callbacks.onClaimYouTubeReward(true, currentSnapshot.youtubePolicy, currentSnapshot.youtubePolicyState)
                    },
                    onClaimPoints = {
                        callbacks.onClaimYouTubeReward(false, currentSnapshot.youtubePolicy, currentSnapshot.youtubePolicyState)
                    },
                    onOpenYouTube = callbacks.onOpenYouTubeApp,
                    onBindCountdownView = { tv -> ytCountdownTv = tv }
                )
            )
        }

        renderGym = {
            gymHost.removeAllViews()
            gymCountdownTv = null
            gymHost.addView(
                buildGymModeSection(
                    context = context,
                    pal = pal,
                    compact = compact,
                    snapshot = currentSnapshot,
                    detailsExpanded = gymExpanded,
                    heartHistoryExpanded = gymHeartHistoryExpanded,
                    callbacks = callbacks,
                    onToggleDetails = {
                        gymExpanded = !gymExpanded
                        renderGym()
                    },
                    onToggleHeartHistory = {
                        gymHeartHistoryExpanded = !gymHeartHistoryExpanded
                        renderGym()
                    },
                    onBindCountdownView = { tv -> gymCountdownTv = tv }
                )
            )
        }

        renderActivity = {
            activityHost.removeAllViews()
            activityHost.addView(
                buildPointActivitySection(
                    context = context,
                    pal = pal,
                    compact = compact,
                    items = currentSnapshot.pointActivity,
                    expandedGroups = expandedActivityGroups,
                    onToggleGroup = { key ->
                        if (expandedActivityGroups.contains(key)) {
                            expandedActivityGroups.remove(key)
                        } else {
                            expandedActivityGroups.add(key)
                        }
                        renderActivity()
                    },
                    callbacks = callbacks
                )
            )
        }

        renderPermissions = {
            permissionsHost.removeAllViews()
            permissionsHost.addView(
                buildPermissionsSection(
                    context = context,
                    pal = pal,
                    compact = compact,
                    stackVertically = stackVertically,
                    state = currentSnapshot.permissions,
                    techDetailsExpanded = permissionsTechExpanded,
                    onToggleTechDetails = {
                        permissionsTechExpanded = !permissionsTechExpanded
                        renderPermissions()
                    },
                    callbacks = callbacks
                )
            )
        }

        // ── Assemble exact ordered sections with clear breathing space ──
        root.addView(buildCompactHeader(context, pal, compact, currentSnapshot, callbacks))
        root.addView(coinsHeroHost)
        root.addView(marketplaceHost)
        root.addView(eligibilityHost)
        root.addView(gymHost)
        root.addView(activityHost)
        root.addView(permissionsHost)
        root.addView(
            buildRewardPathSection(
                context = context,
                pal = pal,
                compact = compact,
                state = currentSnapshot.rewardPath,
                verifiedScore = currentSnapshot.verifiedScore,
                callbacks = callbacks
            )
        )

        // Initial render of interactive sections
        renderCoinsHeroAndMarketplace()
        renderEligibility()
        renderGym()
        renderActivity()
        renderPermissions()

        // Single safe lightweight ticker for live YouTube or Gym active countdowns
        val needsTicker = currentSnapshot.rewardEligibility.isActiveNow || currentSnapshot.gymMode.isActiveNow
        if (callbacks.autoLiveRefresh && needsTicker) {
            val ticker = object : Runnable {
                override fun run() {
                    if (!root.isAttachedToWindow) return
                    if (currentSnapshot.rewardEligibility.isActiveNow && ytCountdownTv != null) {
                        val elapsed = ((SystemClock.elapsedRealtime() - ytStartElapsedMs) / 1000L).toInt()
                        val rem = (ytStartRemainingSec - elapsed).coerceAtLeast(0)
                        ytCountdownTv?.text = if (rem > 0) {
                            "${RewardsDashboardState.formatMinutesSeconds(rem)} remaining"
                        } else {
                            "Session ended"
                        }
                    }
                    val activeGym = currentSnapshot.activeGymSession
                    if (currentSnapshot.gymMode.isActiveNow && activeGym != null && gymCountdownTv != null) {
                        val remMs = (activeGym.accessExpiryMs - callbacks.nowMsProvider()).coerceAtLeast(0L)
                        gymCountdownTv?.text = if (remMs > 0L) {
                            "Remaining ${RewardsDashboardState.formatHoursMinutesSeconds(remMs)}"
                        } else {
                            "Session expired · Enforcing restriction"
                        }
                    }
                    uiHandler.postDelayed(this, 1000L)
                }
            }
            activeTicker = ticker
            uiHandler.post(ticker)
        }

        // Kick off non-blocking background refresh for Marketplace & YouTube Policy
        if (callbacks.autoLiveRefresh) {
            marketplaceFetching = true
            callbacks.onRefreshMarketplace { ov ->
                uiHandler.post {
                    if (!root.isAttachedToWindow) return@post
                    marketplaceFetching = false
                    applyOverviewUpdate(ov)
                    renderCoinsHeroAndMarketplace()
                    renderGym()
                }
            }
            callbacks.onRefreshYouTubePolicy { policy, st ->
                uiHandler.post {
                    if (!root.isAttachedToWindow) return@post
                    val rem = policy?.activeEntitlement?.remainingSeconds ?: 0
                    ytStartElapsedMs = SystemClock.elapsedRealtime()
                    ytStartRemainingSec = rem
                    currentSnapshot = currentSnapshot.copy(
                        youtubePolicy = policy,
                        youtubePolicyState = st,
                        rewardEligibility = RewardsDashboardState.buildRewardEligibilityState(
                            policy = policy,
                            policyState = st,
                            isYouTubeActive = rem > 0,
                            activeRemainingSeconds = rem,
                            fallbackVerifiedScore = currentSnapshot.verifiedScore
                        )
                    )
                    renderEligibility()
                }
            }
        }

        return root
    }

    private fun sectionCardParams(context: Context, bottomDp: Float = 16f): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            bottomMargin = RewardsDashboardComponents.dp(context, bottomDp)
        }
    }

    private fun createSectionCard(
        context: Context,
        compact: Boolean,
        highlighted: Boolean = false,
        tagName: String,
        bottomMarginDp: Float = 16f
    ): LinearLayout {
        val pad = RewardsDashboardComponents.dp(context, if (compact) 16f else 20f)
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            tag = tagName
            setPadding(pad, pad, pad, pad)
            background = RewardsDashboardComponents.createReadableCardDrawable(context, highlighted = highlighted)
            layoutParams = sectionCardParams(context, bottomMarginDp)
        }
    }

    // ── Section A: Compact Header (Readable protective strip + 48dp actions) ──

    private fun buildCompactHeader(
        context: Context,
        pal: EverydayTropicalTheme.TropicalPalette,
        compact: Boolean,
        snapshot: Snapshot,
        callbacks: Callbacks
    ): View {
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            tag = "rewards_section_header"
            val hPad = RewardsDashboardComponents.dp(context, if (compact) 14f else 16f)
            val vPad = RewardsDashboardComponents.dp(context, 12f)
            setPadding(hPad, vPad, hPad, vPad)
            background = GradientDrawable().apply {
                cornerRadius = RewardsDashboardComponents.dpF(context, 16f)
                setColor(RewardsDashboardComponents.readableHeaderBackdropColor(pal))
                setStroke(
                    RewardsDashboardComponents.dp(context, 1f),
                    RewardsDashboardComponents.withAlpha(pal.border, if (pal.isLight) 160 else 135)
                )
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = RewardsDashboardComponents.dp(context, 2f)
                bottomMargin = RewardsDashboardComponents.dp(context, 16f)
            }
        }

        val leftCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        leftCol.addView(TextView(context).apply {
            text = "Rewards"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, T.PAGE_TITLE_SP)
            typeface = EverydayTropicalTheme.serifBold(context)
            tag = "editorial_serif"
            setTextColor(Color.parseColor(pal.textPrimary))
        })

        val metaRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, RewardsDashboardComponents.dp(context, 4f), 0, 0)
        }
        metaRow.addView(View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor(pal.green))
            }
            layoutParams = LinearLayout.LayoutParams(
                RewardsDashboardComponents.dp(context, 8f),
                RewardsDashboardComponents.dp(context, 8f)
            ).apply { rightMargin = RewardsDashboardComponents.dp(context, 7f) }
        })
        metaRow.addView(
            RewardsDashboardComponents.createText(
                context = context,
                text = "${snapshot.statusLabel}  ·  ${snapshot.displayDate}",
                sizeSp = T.SECONDARY_SP,
                colorHex = pal.textSecondary,
                typeface = EverydayTropicalTheme.sansRegular(context),
                extraLineSpacingDp = 1.5f
            )
        )
        leftCol.addView(metaRow)
        container.addView(leftCol)

        val actionsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(RewardsDashboardComponents.dp(context, 8f), 0, 0, 0)
        }
        actionsRow.addView(
            buildHeaderIconButton(context, pal, "Notifications", "rewards_header_notifications", "N") {
                callbacks.onOpenNotifications()
            }
        )
        actionsRow.addView(
            buildHeaderIconButton(context, pal, "Profile", "rewards_header_profile", "P") {
                callbacks.onOpenProfile()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    RewardsDashboardComponents.dp(context, 48f),
                    RewardsDashboardComponents.dp(context, 48f)
                ).apply { leftMargin = RewardsDashboardComponents.dp(context, 8f) }
            }
        )
        container.addView(actionsRow)
        return container
    }

    private fun buildHeaderIconButton(
        context: Context,
        pal: EverydayTropicalTheme.TropicalPalette,
        desc: String,
        tagName: String,
        glyph: String,
        onClick: () -> Unit
    ): TextView {
        val sizePx = RewardsDashboardComponents.dp(context, 48f)
        return TextView(context).apply {
            text = glyph
            setTextSize(TypedValue.COMPLEX_UNIT_SP, T.BUTTON_SP)
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(pal.textPrimary))
            gravity = Gravity.CENTER
            contentDescription = desc
            tag = tagName
            minWidth = sizePx
            minHeight = sizePx
            layoutParams = LinearLayout.LayoutParams(sizePx, sizePx)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(RewardsDashboardComponents.readableSubSurfaceColor(pal))
                setStroke(
                    RewardsDashboardComponents.dp(context, 1.1f),
                    RewardsDashboardComponents.withAlpha(pal.border, if (pal.isLight) 190 else 180)
                )
            }
            setOnClickListener { onClick() }
        }
    }

    // ── Section B: Coins Summary — Main Visual Focus ─────────────────────

    private fun buildCoinsHeroSection(
        context: Context,
        pal: EverydayTropicalTheme.TropicalPalette,
        compact: Boolean,
        hero: RewardsDashboardState.CoinsHeroState,
        onViewHistory: () -> Unit
    ): View {
        val card = createSectionCard(
            context = context,
            compact = compact,
            highlighted = true,
            tagName = "rewards_section_coins_hero"
        )

        // Top row: Emblem + Section label + Sync pill
        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = RewardsDashboardComponents.dp(context, 12f) }
        }
        topRow.addView(RewardsDashboardComponents.CoinEmblemView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                RewardsDashboardComponents.dp(context, 38f),
                RewardsDashboardComponents.dp(context, 38f)
            ).apply { rightMargin = RewardsDashboardComponents.dp(context, 12f) }
        })
        topRow.addView(
            RewardsDashboardComponents.createText(
                context = context,
                text = "Available Coins",
                sizeSp = T.CARD_TITLE_SP,
                colorHex = pal.accentGoldText,
                typeface = EverydayTropicalTheme.sansBold(context),
                preserveColor = true,
                extraLineSpacingDp = 0f
            ).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
        )
        topRow.addView(RewardsDashboardComponents.createStatusPill(context, hero.syncState.label, hero.syncState.tone))
        card.addView(topRow)

        // Primary Hero Coin Value (large, unmistakable, never combined with points)
        val balanceRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = RewardsDashboardComponents.dp(context, 14f) }
        }
        balanceRow.addView(TextView(context).apply {
            text = RewardsDashboardState.formatWholeNumber(hero.availableCoins)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, T.HERO_VALUE_SP)
            typeface = EverydayTropicalTheme.serifBold(context)
            tag = "editorial_serif"
            setTextColor(Color.parseColor(pal.textPrimary))
        })
        balanceRow.addView(
            RewardsDashboardComponents.createText(
                context = context,
                text = if (hero.availableCoins == 1) "Coin" else "Coins",
                sizeSp = T.CARD_TITLE_SP,
                colorHex = pal.accentGoldText,
                typeface = EverydayTropicalTheme.sansBold(context),
                preserveColor = true,
                extraLineSpacingDp = 0f
            ).apply {
                setPadding(RewardsDashboardComponents.dp(context, 10f), 0, 0, RewardsDashboardComponents.dp(context, 4f))
            }
        )
        card.addView(balanceRow)

        // Separate Eligible Points block (distinct from Coins, never squeezed side-by-side)
        val eligiblePanel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val p = RewardsDashboardComponents.dp(context, 14f)
            setPadding(p, p, p, p)
            background = RewardsDashboardComponents.createSubSurfaceDrawable(context)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = RewardsDashboardComponents.dp(context, 12f) }
        }
        eligiblePanel.addView(
            RewardsDashboardComponents.createText(
                context = context,
                text = "Eligible points balance",
                sizeSp = T.SECONDARY_SP,
                colorHex = pal.textSecondary,
                typeface = EverydayTropicalTheme.sansRegular(context),
                extraLineSpacingDp = 1f
            )
        )
        eligiblePanel.addView(
            RewardsDashboardComponents.createText(
                context = context,
                text = "${RewardsDashboardState.formatWholeNumber(hero.eligiblePointsBalance)} pts",
                sizeSp = T.PROMINENT_VALUE_SP,
                colorHex = pal.textPrimary,
                typeface = EverydayTropicalTheme.monoBold(context),
                extraLineSpacingDp = 0f
            ).apply {
                tag = "telemetry_type"
                setPadding(0, RewardsDashboardComponents.dp(context, 4f), 0, RewardsDashboardComponents.dp(context, 8f))
            }
        )
        eligiblePanel.addView(
            RewardsDashboardComponents.createText(
                context = context,
                text = hero.conversionRuleText,
                sizeSp = T.BODY_SP,
                colorHex = pal.textPrimary,
                typeface = EverydayTropicalTheme.sansBold(context)
            )
        )
        eligiblePanel.addView(
            RewardsDashboardComponents.createText(
                context = context,
                text = "${RewardsDashboardState.formatWholeNumber(hero.pointsToNextCoin)} pts remaining until your next Coin",
                sizeSp = T.SECONDARY_SP,
                colorHex = pal.textSecondary,
                typeface = EverydayTropicalTheme.sansRegular(context)
            ).apply {
                setPadding(0, RewardsDashboardComponents.dp(context, 3f), 0, 0)
            }
        )
        card.addView(eligiblePanel)

        // Coin debt notice — shown ONLY when coinDebt > 0
        if (hero.hasCoinDebt && !hero.debtNotice.isNullOrBlank()) {
            card.addView(TextView(context).apply {
                text = hero.debtNotice
                setTextSize(TypedValue.COMPLEX_UNIT_SP, T.SECONDARY_SP)
                typeface = EverydayTropicalTheme.sansRegular(context)
                tag = "rewards_coin_debt_notice"
                setTextColor(Color.parseColor(pal.error))
                setLineSpacing(RewardsDashboardComponents.dpF(context, 2.5f), 1.06f)
                val p = RewardsDashboardComponents.dp(context, 14f)
                setPadding(p, p, p, p)
                background = GradientDrawable().apply {
                    cornerRadius = RewardsDashboardComponents.dpF(context, 12f)
                    setColor(RewardsDashboardComponents.withAlpha(pal.errorSoft, 235))
                    setStroke(RewardsDashboardComponents.dp(context, 1f), RewardsDashboardComponents.withAlpha(pal.error, 145))
                }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = RewardsDashboardComponents.dp(context, 12f) }
            })
        }

        // Full-width >=48dp View Coin History button
        val historyLabel = if (hero.historyCount > 0) {
            "View Coin History (${hero.historyCount})"
        } else {
            "View Coin History"
        }
        card.addView(
            RewardsDashboardComponents.createTonalButton(
                context = context,
                label = historyLabel,
                primary = false,
                accentHex = pal.accentGoldText,
                fullWidth = true
            ) {
                onViewHistory()
            }.apply {
                tag = "rewards_view_coin_history"
            }
        )

        return card
    }

    // ── Section C: Marketplace (Readable Status Row + Clear Offline State) ──

    private fun buildMarketplaceSection(
        context: Context,
        pal: EverydayTropicalTheme.TropicalPalette,
        compact: Boolean,
        stackVertically: Boolean,
        hero: RewardsDashboardState.CoinsHeroState,
        gymMode: RewardsDashboardState.GymModeSummaryState,
        products: List<RewardsDashboardState.MarketplaceProductItem>,
        purchases: List<RewardsDashboardState.PurchasedPackageItem>,
        purchaseInFlightIds: Set<String>,
        onRefresh: () -> Unit,
        onPurchase: (RewardsDashboardState.MarketplaceProductItem, () -> Unit) -> Unit,
        onRefund: (RewardsDashboardState.PurchasedPackageItem, () -> Unit) -> Unit
    ): View {
        val card = createSectionCard(
            context = context,
            compact = compact,
            highlighted = false,
            tagName = "rewards_section_marketplace"
        )

        // Section title
        card.addView(TextView(context).apply {
            text = "Coins Marketplace"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, T.SECTION_HEADING_SP)
            typeface = EverydayTropicalTheme.serifBold(context)
            tag = "editorial_serif"
            setTextColor(Color.parseColor(pal.textPrimary))
            setPadding(0, 0, 0, RewardsDashboardComponents.dp(context, 10f))
        })

        // Dedicated readable Status & Refresh bar (NOT a tiny floating pill)
        val statusBar = LinearLayout(context).apply {
            orientation = if (stackVertically) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity = if (stackVertically) Gravity.START else Gravity.CENTER_VERTICAL
            val p = RewardsDashboardComponents.dp(context, 12f)
            setPadding(p, p, p, p)
            background = RewardsDashboardComponents.createSubSurfaceDrawable(
                context,
                accentBorderHex = if (hero.syncState == RewardsDashboardState.MarketplaceSyncState.OFFLINE) pal.amber else null
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = RewardsDashboardComponents.dp(context, 14f) }
        }

        val statusCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = if (stackVertically) {
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = RewardsDashboardComponents.dp(context, 10f)
                }
            } else {
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    rightMargin = RewardsDashboardComponents.dp(context, 10f)
                }
            }
        }
        val statusDescription = when (hero.syncState) {
            RewardsDashboardState.MarketplaceSyncState.SYNCED -> "Online · Live packages up to date"
            RewardsDashboardState.MarketplaceSyncState.SYNCING -> "Connecting to marketplace…"
            RewardsDashboardState.MarketplaceSyncState.SYNC_PENDING -> "Online · Pending local coin updates"
            RewardsDashboardState.MarketplaceSyncState.OFFLINE -> "Offline · Server connection unavailable"
        }
        statusCol.addView(
            RewardsDashboardComponents.createStatusPill(context, hero.syncState.label, hero.syncState.tone).apply {
                tag = "rewards_marketplace_sync_pill"
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = RewardsDashboardComponents.dp(context, 6f) }
            }
        )
        statusCol.addView(
            RewardsDashboardComponents.createText(
                context = context,
                text = statusDescription,
                sizeSp = T.SECONDARY_SP,
                colorHex = pal.textPrimary,
                typeface = EverydayTropicalTheme.sansRegular(context)
            )
        )
        statusBar.addView(statusCol)

        statusBar.addView(
            RewardsDashboardComponents.createTonalButton(
                context = context,
                label = if (hero.syncState == RewardsDashboardState.MarketplaceSyncState.SYNCING) "Syncing…" else "Refresh",
                primary = false,
                enabled = hero.syncState != RewardsDashboardState.MarketplaceSyncState.SYNCING,
                accentHex = pal.accentGoldText,
                fullWidth = stackVertically
            ) {
                onRefresh()
            }.apply {
                tag = "rewards_marketplace_refresh_btn"
            }
        )
        card.addView(statusBar)

        // Explicit Offline Explanation Callout
        if (hero.syncState == RewardsDashboardState.MarketplaceSyncState.OFFLINE) {
            val offlineBox = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                val p = RewardsDashboardComponents.dp(context, 14f)
                setPadding(p, p, p, p)
                background = GradientDrawable().apply {
                    cornerRadius = RewardsDashboardComponents.dpF(context, 14f)
                    setColor(RewardsDashboardComponents.withAlpha(pal.amberSoft, 230))
                    setStroke(RewardsDashboardComponents.dp(context, 1f), RewardsDashboardComponents.withAlpha(pal.amber, 145))
                }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = RewardsDashboardComponents.dp(context, 14f) }
            }
            offlineBox.addView(
                RewardsDashboardComponents.createText(
                    context = context,
                    text = "Marketplace requires an active connection",
                    sizeSp = T.BODY_SP,
                    colorHex = pal.amber,
                    typeface = EverydayTropicalTheme.sansBold(context),
                    preserveColor = true
                )
            )
            offlineBox.addView(
                RewardsDashboardComponents.createText(
                    context = context,
                    text = "Browsing live packages or purchasing passes requires a working connection to the StrictRecords server. Check your network and tap Refresh when back online.",
                    sizeSp = T.SECONDARY_SP,
                    colorHex = pal.textPrimary,
                    typeface = EverydayTropicalTheme.sansRegular(context)
                ).apply {
                    tag = "rewards_marketplace_offline_notice"
                    setPadding(0, RewardsDashboardComponents.dp(context, 4f), 0, 0)
                }
            )
            card.addView(offlineBox)
        }

        // Product list
        if (products.isEmpty()) {
            if (hero.syncState != RewardsDashboardState.MarketplaceSyncState.OFFLINE) {
                card.addView(
                    RewardsDashboardComponents.createText(
                        context = context,
                        text = if (hero.syncState == RewardsDashboardState.MarketplaceSyncState.SYNCING) {
                            "Loading marketplace packages…"
                        } else {
                            "No marketplace packages are available right now. Tap Refresh to check again."
                        },
                        sizeSp = T.BODY_SP,
                        colorHex = pal.textSecondary,
                        typeface = EverydayTropicalTheme.sansRegular(context)
                    ).apply {
                        setPadding(0, RewardsDashboardComponents.dp(context, 2f), 0, RewardsDashboardComponents.dp(context, 14f))
                    }
                )
            }
        } else {
            val previewProducts = products.take(6)
            previewProducts.forEachIndexed { idx, prod ->
                val isInFlight = purchaseInFlightIds.contains(prod.productId) ||
                    CoinsMarketplaceManager.isPurchaseInFlight(prod.productId)
                card.addView(
                    buildProductRowCard(context, pal, stackVertically, prod, hero, gymMode, isInFlight) {
                        onPurchase(prod) {}
                    }.apply {
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply {
                            bottomMargin = RewardsDashboardComponents.dp(context, if (idx == previewProducts.lastIndex) 14f else 12f)
                        }
                    }
                )
            }
        }

        // Active / Unused purchased packages summary
        val activeOrUnused = purchases.filter { it.status == "ACTIVE" || it.status == "PURCHASED_UNUSED" }
        if (activeOrUnused.isNotEmpty()) {
            val pkgBox = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                val p = RewardsDashboardComponents.dp(context, 14f)
                setPadding(p, p, p, p)
                background = RewardsDashboardComponents.createSubSurfaceDrawable(context, accentBorderHex = pal.green)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = RewardsDashboardComponents.dp(context, 14f) }
            }
            val firstPkg = activeOrUnused.first()
            pkgBox.addView(
                RewardsDashboardComponents.createText(
                    context = context,
                    text = if (activeOrUnused.size == 1) "Purchased pass ready" else "${activeOrUnused.size} purchased passes ready",
                    sizeSp = T.SECONDARY_SP,
                    colorHex = pal.green,
                    typeface = EverydayTropicalTheme.sansBold(context),
                    preserveColor = true
                )
            )
            val pkgSummary = buildString {
                append(firstPkg.productName)
                if (firstPkg.remainingSeconds > 0) {
                    append("  ·  ${RewardsDashboardState.formatMinutesSeconds(firstPkg.remainingSeconds)} left")
                }
            }
            pkgBox.addView(
                RewardsDashboardComponents.createText(
                    context = context,
                    text = pkgSummary,
                    sizeSp = T.BODY_SP,
                    colorHex = pal.textPrimary,
                    typeface = EverydayTropicalTheme.sansBold(context)
                ).apply {
                    setPadding(0, RewardsDashboardComponents.dp(context, 3f), 0, 0)
                }
            )
            if (firstPkg.canRefund) {
                pkgBox.addView(
                    RewardsDashboardComponents.createTonalButton(
                        context = context,
                        label = "Refund Unused Pass",
                        primary = false,
                        accentHex = pal.amber,
                        fullWidth = true
                    ) {
                        onRefund(firstPkg) {}
                    }.apply {
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { topMargin = RewardsDashboardComponents.dp(context, 10f) }
                    }
                )
            }
            card.addView(pkgBox)
        }

        // Full-width View Marketplace CTA
        card.addView(
            RewardsDashboardComponents.createTonalButton(
                context = context,
                label = "View Full Marketplace",
                primary = false,
                fullWidth = true
            ) {
                RewardsDashboardComponents.showFullMarketplaceModal(
                    context = context,
                    hero = hero,
                    products = products,
                    purchases = purchases,
                    onPurchase = onPurchase,
                    onRefund = onRefund
                )
            }.apply {
                tag = "rewards_view_marketplace_btn"
            }
        )

        return card
    }

    private fun buildProductRowCard(
        context: Context,
        pal: EverydayTropicalTheme.TropicalPalette,
        stackVertically: Boolean,
        product: RewardsDashboardState.MarketplaceProductItem,
        hero: RewardsDashboardState.CoinsHeroState,
        gymMode: RewardsDashboardState.GymModeSummaryState,
        isPurchaseInFlight: Boolean,
        onPurchase: () -> Unit
    ): View {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = RewardsDashboardComponents.dp(context, 16f)
            setPadding(pad, pad, pad, pad)
            background = RewardsDashboardComponents.createSubSurfaceDrawable(
                context,
                accentBorderHex = if (product.kind == RewardsDashboardState.ProductKind.GYM_HEART) pal.green else null
            )
        }

        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topRow.addView(RewardsDashboardComponents.ProductBadgeView(context, product.kind).apply {
            layoutParams = LinearLayout.LayoutParams(
                RewardsDashboardComponents.dp(context, 44f),
                RewardsDashboardComponents.dp(context, 44f)
            ).apply { rightMargin = RewardsDashboardComponents.dp(context, 12f) }
        })

        val infoCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        infoCol.addView(
            RewardsDashboardComponents.createText(
                context = context,
                text = product.name,
                sizeSp = T.CARD_TITLE_SP,
                colorHex = pal.textPrimary,
                typeface = EverydayTropicalTheme.sansBold(context)
            )
        )
        val priceUnit = if (product.priceCoins == 1) "Coin" else "Coins"
        val subtitleLine = if (product.kind == RewardsDashboardState.ProductKind.GYM_HEART) {
            "${product.quantityGranted} Heart  ·  ${product.priceCoins} $priceUnit"
        } else {
            "${product.durationLabel}  ·  ${product.priceCoins} $priceUnit"
        }
        infoCol.addView(
            RewardsDashboardComponents.createText(
                context = context,
                text = subtitleLine,
                sizeSp = T.SECONDARY_SP,
                colorHex = pal.textSecondary,
                typeface = EverydayTropicalTheme.sansRegular(context)
            ).apply {
                setPadding(0, RewardsDashboardComponents.dp(context, 2f), 0, 0)
            }
        )
        if (product.kind == RewardsDashboardState.ProductKind.GYM_HEART) {
            infoCol.addView(
                RewardsDashboardComponents.createText(
                    context = context,
                    text = "Balance: ${hero.availableCoins} Coins  ·  Free: ${gymMode.weeklyFreeHearts}/${gymMode.weeklyMaxHearts}  ·  Purchased: ${gymMode.availablePurchasedHearts}",
                    sizeSp = T.METADATA_SP,
                    colorHex = pal.green,
                    typeface = EverydayTropicalTheme.sansBold(context),
                    preserveColor = true
                ).apply {
                    setPadding(0, RewardsDashboardComponents.dp(context, 4f), 0, 0)
                }
            )
        }
        topRow.addView(infoCol)

        val buyEnabled = product.canPurchase && !isPurchaseInFlight
        val compactBuyLabel = when {
            isPurchaseInFlight -> "Purchasing…"
            product.canPurchase -> "Purchase"
            else -> "Locked"
        }
        if (!stackVertically) {
            topRow.addView(
                RewardsDashboardComponents.createTonalButton(
                    context = context,
                    label = compactBuyLabel,
                    primary = buyEnabled,
                    enabled = buyEnabled
                ) {
                    if (isPurchaseInFlight) return@createTonalButton
                    if (!product.canPurchase) {
                        Toast.makeText(context, product.unavailableReason ?: "Cannot purchase right now", Toast.LENGTH_SHORT).show()
                    } else {
                        onPurchase()
                    }
                }.apply {
                    tag = "rewards_buy_${product.productId}"
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { leftMargin = RewardsDashboardComponents.dp(context, 10f) }
                }
            )
        }
        card.addView(topRow)

        if (!product.unavailableReason.isNullOrBlank()) {
            card.addView(
                RewardsDashboardComponents.createText(
                    context = context,
                    text = product.unavailableReason,
                    sizeSp = T.SECONDARY_SP,
                    colorHex = pal.amber,
                    typeface = EverydayTropicalTheme.sansRegular(context),
                    preserveColor = true
                ).apply {
                    setPadding(0, RewardsDashboardComponents.dp(context, 8f), 0, 0)
                }
            )
        }

        if (stackVertically) {
            val fullBuyLabel = when {
                isPurchaseInFlight -> "Purchasing…"
                product.canPurchase -> "Purchase (${product.priceCoins} $priceUnit)"
                else -> "Unavailable"
            }
            card.addView(
                RewardsDashboardComponents.createTonalButton(
                    context = context,
                    label = fullBuyLabel,
                    primary = buyEnabled,
                    enabled = buyEnabled,
                    fullWidth = true
                ) {
                    if (isPurchaseInFlight) return@createTonalButton
                    if (!product.canPurchase) {
                        Toast.makeText(context, product.unavailableReason ?: "Cannot purchase right now", Toast.LENGTH_SHORT).show()
                    } else {
                        onPurchase()
                    }
                }.apply {
                    tag = "rewards_buy_${product.productId}"
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = RewardsDashboardComponents.dp(context, 10f) }
                }
            )
        }

        return card
    }

    // ── Section D: Reward Eligibility (Clean Vertical Rows, No Compression) ──

    private fun buildRewardEligibilitySection(
        context: Context,
        pal: EverydayTropicalTheme.TropicalPalette,
        compact: Boolean,
        state: RewardsDashboardState.RewardEligibilityState,
        detailsExpanded: Boolean,
        onToggleDetails: () -> Unit,
        onRefresh: () -> Unit,
        onClaimScheduled: () -> Unit,
        onClaimPoints: () -> Unit,
        onOpenYouTube: () -> Unit,
        onBindCountdownView: (TextView) -> Unit
    ): View {
        val card = createSectionCard(
            context = context,
            compact = compact,
            highlighted = false,
            tagName = "rewards_section_eligibility"
        )

        // Section Heading + Eligibility Badge
        card.addView(TextView(context).apply {
            text = "Reward Eligibility"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, T.SECTION_HEADING_SP)
            typeface = EverydayTropicalTheme.serifBold(context)
            tag = "editorial_serif"
            setTextColor(Color.parseColor(pal.textPrimary))
            setPadding(0, 0, 0, RewardsDashboardComponents.dp(context, 8f))
        })

        // 1. Current Eligibility (prominent result visible without expanding)
        val statusRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = RewardsDashboardComponents.dp(context, 10f) }
        }
        statusRow.addView(RewardsDashboardComponents.createStatusPill(context, state.statusBadge, state.statusTone))
        card.addView(statusRow)

        card.addView(
            RewardsDashboardComponents.createText(
                context = context,
                text = state.headline,
                sizeSp = T.CARD_TITLE_SP,
                colorHex = pal.textPrimary,
                typeface = EverydayTropicalTheme.sansBold(context)
            )
        )
        card.addView(
            RewardsDashboardComponents.createText(
                context = context,
                text = state.conciseSummary,
                sizeSp = T.BODY_SP,
                colorHex = pal.textSecondary,
                typeface = EverydayTropicalTheme.sansRegular(context)
            ).apply {
                setPadding(0, RewardsDashboardComponents.dp(context, 4f), 0, RewardsDashboardComponents.dp(context, 12f))
            }
        )

        // Active live countdown
        if (state.isActiveNow) {
            val activeBox = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                val p = RewardsDashboardComponents.dp(context, 14f)
                setPadding(p, p, p, p)
                background = RewardsDashboardComponents.createSubSurfaceDrawable(context, accentBorderHex = pal.green)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = RewardsDashboardComponents.dp(context, 14f) }
            }
            val countdownTv = RewardsDashboardComponents.createText(
                context = context,
                text = "${RewardsDashboardState.formatMinutesSeconds(state.activeRemainingSeconds)} remaining",
                sizeSp = T.PROMINENT_VALUE_SP,
                colorHex = pal.green,
                typeface = EverydayTropicalTheme.monoBold(context),
                preserveColor = true,
                extraLineSpacingDp = 0f
            )
            onBindCountdownView(countdownTv)
            activeBox.addView(countdownTv)
            if (!state.activeSourceLabel.isNullOrBlank()) {
                activeBox.addView(
                    RewardsDashboardComponents.createText(
                        context = context,
                        text = state.activeSourceLabel,
                        sizeSp = T.SECONDARY_SP,
                        colorHex = pal.textSecondary,
                        typeface = EverydayTropicalTheme.sansRegular(context)
                    ).apply {
                        setPadding(0, RewardsDashboardComponents.dp(context, 4f), 0, 0)
                    }
                )
            }
            card.addView(activeBox)
        }

        // Tampering warning notice
        if (state.hasTamperingLock && !state.tamperingSummary.isNullOrBlank()) {
            card.addView(
                RewardsDashboardComponents.createText(
                    context = context,
                    text = state.tamperingSummary,
                    sizeSp = T.SECONDARY_SP,
                    colorHex = pal.error,
                    typeface = EverydayTropicalTheme.sansRegular(context),
                    preserveColor = true
                ).apply {
                    val p = RewardsDashboardComponents.dp(context, 12f)
                    setPadding(p, p, p, p)
                    background = GradientDrawable().apply {
                        cornerRadius = RewardsDashboardComponents.dpF(context, 12f)
                        setColor(RewardsDashboardComponents.withAlpha(pal.errorSoft, 235))
                        setStroke(RewardsDashboardComponents.dp(context, 1f), RewardsDashboardComponents.withAlpha(pal.error, 145))
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = RewardsDashboardComponents.dp(context, 14f) }
                }
            )
        }

        // 2–5. Clearly separated vertical fact rows inside a quiet sub-block
        val factsBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val p = RewardsDashboardComponents.dp(context, 14f)
            setPadding(p, p, p, RewardsDashboardComponents.dp(context, 6f))
            background = RewardsDashboardComponents.createSubSurfaceDrawable(context)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = RewardsDashboardComponents.dp(context, 14f) }
        }
        val reqLabelValue = state.requiredPointsText.ifBlank { state.pointsRequirementText }
        val curLabelValue = state.currentPointsText.ifBlank { state.pointsRequirementText }
        factsBox.addView(
            RewardsDashboardComponents.createDetailFactRow(
                context = context,
                label = "Points requirement",
                value = "$reqLabelValue (${state.pointsRequirementText})",
                monospaceValue = false
            )
        )
        factsBox.addView(
            RewardsDashboardComponents.createDetailFactRow(
                context = context,
                label = "Current verified points",
                value = curLabelValue,
                monospaceValue = true
            )
        )
        factsBox.addView(
            RewardsDashboardComponents.createDetailFactRow(
                context = context,
                label = "Alternate-day schedule",
                value = state.scheduleText
            )
        )
        if (!state.nextClaimText.isNullOrBlank()) {
            factsBox.addView(
                RewardsDashboardComponents.createDetailFactRow(
                    context = context,
                    label = "Next eligible claim time",
                    value = state.nextClaimText,
                    bottomMarginDp = 6f
                )
            )
        }
        card.addView(factsBox)

        // Primary Reward Actions (full-width, >=48dp)
        if (state.isActiveNow) {
            card.addView(
                RewardsDashboardComponents.createTonalButton(
                    context = context,
                    label = "Open YouTube",
                    primary = true,
                    accentHex = pal.green,
                    fullWidth = true
                ) {
                    onOpenYouTube()
                }.apply {
                    tag = "rewards_open_yt_btn"
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = RewardsDashboardComponents.dp(context, 10f) }
                }
            )
        } else {
            if (state.canClaimScheduled) {
                card.addView(
                    RewardsDashboardComponents.createTonalButton(
                        context = context,
                        label = "Claim Scheduled YouTube (20m)",
                        primary = true,
                        fullWidth = true
                    ) {
                        onClaimScheduled()
                    }.apply {
                        tag = "rewards_claim_yt_scheduled"
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { bottomMargin = RewardsDashboardComponents.dp(context, 10f) }
                    }
                )
            }
            if (state.canClaimPoints) {
                card.addView(
                    RewardsDashboardComponents.createTonalButton(
                        context = context,
                        label = "Claim Points YouTube (20m)",
                        primary = !state.canClaimScheduled,
                        accentHex = if (state.canClaimScheduled) pal.accentGoldText else null,
                        fullWidth = true
                    ) {
                        onClaimPoints()
                    }.apply {
                        tag = "rewards_claim_yt_points"
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { bottomMargin = RewardsDashboardComponents.dp(context, 10f) }
                    }
                )
            }
        }

        // Expandable Policy Details + Refresh (both >=48dp touch targets)
        card.addView(
            RewardsDashboardComponents.createTonalButton(
                context = context,
                label = if (detailsExpanded) "Hide Reward Policy Details ▲" else "Reward Policy Details ▼",
                primary = false,
                fullWidth = true
            ) {
                onToggleDetails()
            }.apply {
                tag = "rewards_yt_policy_toggle"
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = RewardsDashboardComponents.dp(context, 8f) }
            }
        )

        if (detailsExpanded) {
            card.addView(
                RewardsDashboardComponents.createText(
                    context = context,
                    text = state.policyDetailsText,
                    sizeSp = T.SECONDARY_SP,
                    colorHex = pal.textSecondary,
                    typeface = EverydayTropicalTheme.sansRegular(context)
                ).apply {
                    val p = RewardsDashboardComponents.dp(context, 14f)
                    setPadding(p, p, p, p)
                    background = RewardsDashboardComponents.createSubSurfaceDrawable(context)
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = RewardsDashboardComponents.dp(context, 10f) }
                }
            )
        }

        card.addView(
            RewardsDashboardComponents.createTonalButton(
                context = context,
                label = "Refresh Eligibility",
                primary = false,
                accentHex = pal.accentGoldText,
                fullWidth = true
            ) {
                onRefresh()
            }.apply {
                tag = "rewards_yt_refresh_btn"
            }
        )

        return card
    }

    // ── Section E: Gym Mode (Three Clear Sub-Sections) ───────────────────

    private fun buildGymModeSection(
        context: Context,
        pal: EverydayTropicalTheme.TropicalPalette,
        compact: Boolean,
        snapshot: Snapshot,
        detailsExpanded: Boolean,
        heartHistoryExpanded: Boolean,
        callbacks: Callbacks,
        onToggleDetails: () -> Unit,
        onToggleHeartHistory: () -> Unit,
        onBindCountdownView: (TextView) -> Unit
    ): View {
        val state = snapshot.gymMode
        val card = createSectionCard(
            context = context,
            compact = compact,
            highlighted = false,
            tagName = "rewards_section_gym_mode"
        )

        // Card Heading + Status Badge
        card.addView(TextView(context).apply {
            text = "Gym Mode"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, T.SECTION_HEADING_SP)
            typeface = EverydayTropicalTheme.serifBold(context)
            tag = "editorial_serif"
            setTextColor(Color.parseColor(pal.textPrimary))
            setPadding(0, 0, 0, RewardsDashboardComponents.dp(context, 8f))
        })

        // ── Sub-section 1: Gym Status ────────────────────────────────────
        card.addView(RewardsDashboardComponents.createSubSectionLabel(context, "1. Gym status"))
        val statusBlock = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val p = RewardsDashboardComponents.dp(context, 14f)
            setPadding(p, p, p, RewardsDashboardComponents.dp(context, 6f))
            background = RewardsDashboardComponents.createSubSurfaceDrawable(context)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        val badgeRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = RewardsDashboardComponents.dp(context, 10f) }
        }
        badgeRow.addView(RewardsDashboardComponents.createStatusPill(context, state.statusBadge, state.statusTone))
        if (!state.syncLabel.isNullOrBlank()) {
            badgeRow.addView(
                RewardsDashboardComponents.createText(
                    context = context,
                    text = state.syncLabel,
                    sizeSp = T.METADATA_SP,
                    colorHex = pal.textSecondary,
                    typeface = EverydayTropicalTheme.sansRegular(context),
                    extraLineSpacingDp = 1f
                ).apply {
                    setPadding(RewardsDashboardComponents.dp(context, 10f), 0, 0, 0)
                }
            )
        }
        statusBlock.addView(badgeRow)
        statusBlock.addView(
            RewardsDashboardComponents.createDetailFactRow(
                context = context,
                label = "Scheduled time",
                value = state.scheduledTimeText,
                monospaceValue = true
            )
        )
        statusBlock.addView(
            RewardsDashboardComponents.createDetailFactRow(
                context = context,
                label = "Activation window",
                value = state.activationWindowText,
                bottomMarginDp = 6f
            )
        )
        card.addView(statusBlock)

        // Active Gym countdown banner
        if (state.isActiveNow) {
            val activeBanner = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                val p = RewardsDashboardComponents.dp(context, 14f)
                setPadding(p, p, p, p)
                background = RewardsDashboardComponents.createSubSurfaceDrawable(context, accentBorderHex = pal.green)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = RewardsDashboardComponents.dp(context, 12f) }
            }
            val cdTv = RewardsDashboardComponents.createText(
                context = context,
                text = "Remaining ${RewardsDashboardState.formatHoursMinutesSeconds(state.activeRemainingMs)}",
                sizeSp = T.PROMINENT_VALUE_SP,
                colorHex = pal.green,
                typeface = EverydayTropicalTheme.monoBold(context),
                preserveColor = true,
                extraLineSpacingDp = 0f
            )
            onBindCountdownView(cdTv)
            activeBanner.addView(cdTv)
            activeBanner.addView(
                RewardsDashboardComponents.createText(
                    context = context,
                    text = "Samsung Music & Spotify permitted while workout session is active.",
                    sizeSp = T.SECONDARY_SP,
                    colorHex = pal.textSecondary,
                    typeface = EverydayTropicalTheme.sansRegular(context)
                ).apply {
                    setPadding(0, RewardsDashboardComponents.dp(context, 4f), 0, 0)
                }
            )
            card.addView(activeBanner)
        }

        // ── Sub-section 2: Today's Gym Record ────────────────────────────
        card.addView(RewardsDashboardComponents.createHairlineDivider(context, 14f, 12f))
        card.addView(RewardsDashboardComponents.createSubSectionLabel(context, "2. Today's gym record"))

        val recordBlock = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val p = RewardsDashboardComponents.dp(context, 14f)
            setPadding(p, p, p, RewardsDashboardComponents.dp(context, 6f))
            background = RewardsDashboardComponents.createSubSurfaceDrawable(context)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        recordBlock.addView(
            RewardsDashboardComponents.createDetailFactRow(
                context = context,
                label = "Completion state",
                value = state.completionStatusText
            )
        )
        recordBlock.addView(
            RewardsDashboardComponents.createDetailFactRow(
                context = context,
                label = "Selected activity",
                value = state.selectedActivityText
            )
        )
        recordBlock.addView(
            RewardsDashboardComponents.createDetailFactRow(
                context = context,
                label = "Verification status",
                value = state.verificationStatusText,
                bottomMarginDp = 6f
            )
        )
        card.addView(recordBlock)

        // Preserved daily gym decision setup / update host
        val decisionHost = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = RewardsDashboardComponents.dp(context, 10f) }
        }
        callbacks.onAttachDailyGymDecision(decisionHost, snapshot.todayIsoDate)
        if (decisionHost.childCount > 0) {
            card.addView(decisionHost)
        }

        // ── Sub-section 3: Accountability ────────────────────────────────
        card.addView(RewardsDashboardComponents.createHairlineDivider(context, 14f, 12f))
        card.addView(RewardsDashboardComponents.createSubSectionLabel(context, "3. Accountability"))

        val heartsBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val p = RewardsDashboardComponents.dp(context, 14f)
            setPadding(p, p, p, p)
            background = RewardsDashboardComponents.createSubSurfaceDrawable(context)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = RewardsDashboardComponents.dp(context, 12f) }
        }
        val heartsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = RewardsDashboardComponents.dp(context, 8f) }
        }
        heartsRow.addView(RewardsDashboardComponents.GymHeartsView(context, state.weeklyFreeHearts, state.weeklyMaxHearts).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = RewardsDashboardComponents.dp(context, 12f) }
        })
        heartsRow.addView(
            RewardsDashboardComponents.createText(
                context = context,
                text = "Total Available: ${state.totalAvailableHearts}",
                sizeSp = T.CARD_TITLE_SP,
                colorHex = pal.textPrimary,
                typeface = EverydayTropicalTheme.monoBold(context),
                extraLineSpacingDp = 0f
            )
        )
        heartsBox.addView(heartsRow)
        heartsBox.addView(
            RewardsDashboardComponents.createText(
                context = context,
                text = "Weekly Free: ${state.weeklyFreeHearts}/${state.weeklyMaxHearts}  ·  Purchased: ${state.availablePurchasedHearts}  ·  Total Available: ${state.totalAvailableHearts}",
                sizeSp = T.SECONDARY_SP,
                colorHex = pal.green,
                typeface = EverydayTropicalTheme.sansBold(context),
                preserveColor = true
            ).apply {
                tag = "rewards_gym_heart_inventory_breakdown"
                setPadding(0, 0, 0, RewardsDashboardComponents.dp(context, 4f))
            }
        )
        heartsBox.addView(
            RewardsDashboardComponents.createText(
                context = context,
                text = state.heartsSummaryText,
                sizeSp = T.SECONDARY_SP,
                colorHex = pal.textSecondary,
                typeface = EverydayTropicalTheme.sansRegular(context)
            )
        )

        // Heart History & Purchase Receipts (when available from real DB ledger or marketplace receipts)
        val totalHeartRecords = state.heartHistory.size + state.receipts.size
        if (totalHeartRecords > 0) {
            heartsBox.addView(
                RewardsDashboardComponents.createTonalButton(
                    context = context,
                    label = if (heartHistoryExpanded) {
                        "Hide Heart History ($totalHeartRecords) ▲"
                    } else {
                        "View Heart History ($totalHeartRecords) ▼"
                    },
                    primary = false,
                    fullWidth = true
                ) {
                    onToggleHeartHistory()
                }.apply {
                    tag = "rewards_gym_heart_history_toggle"
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = RewardsDashboardComponents.dp(context, 10f) }
                }
            )
            if (heartHistoryExpanded) {
                state.receipts.forEachIndexed { rIdx, receipt ->
                    heartsBox.addView(RewardsDashboardComponents.createHairlineDivider(context, 8f, 8f))
                    val recRow = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(0, RewardsDashboardComponents.dp(context, if (rIdx == 0) 4f else 0f), 0, 0)
                    }
                    recRow.addView(
                        RewardsDashboardComponents.createText(
                            context = context,
                            text = "${receipt.productName}  ·  -${receipt.coinsSpent} Coins  ·  +${receipt.heartsReceived} Heart",
                            sizeSp = T.BODY_SP,
                            colorHex = pal.accentGoldText,
                            typeface = EverydayTropicalTheme.sansBold(context),
                            preserveColor = true
                        )
                    )
                    val metaParts = listOfNotNull(
                        receipt.purchasedAtLabel.takeIf { it.isNotBlank() },
                        receipt.txId.takeIf { it.isNotBlank() }?.let { "Tx: $it" },
                        receipt.purchaseId.takeIf { it.isNotBlank() }?.let { "ID: $it" }
                    )
                    if (metaParts.isNotEmpty()) {
                        recRow.addView(
                            RewardsDashboardComponents.createText(
                                context = context,
                                text = metaParts.joinToString("  ·  "),
                                sizeSp = T.METADATA_SP,
                                colorHex = pal.textSecondary,
                                typeface = EverydayTropicalTheme.sansRegular(context)
                            ).apply { setPadding(0, RewardsDashboardComponents.dp(context, 2f), 0, 0) }
                        )
                    }
                    recRow.addView(
                        RewardsDashboardComponents.createTonalButton(
                            context = context,
                            label = "View Receipt",
                            primary = false,
                            accentHex = pal.accentGoldText,
                            fullWidth = false
                        ) {
                            val cb = callbacks.onShowReceipt
                            if (cb != null) {
                                cb(receipt)
                            } else {
                                RewardsDashboardComponents.showGymHeartReceiptModal(context, receipt)
                            }
                        }.apply {
                            tag = "rewards_view_receipt_${receipt.purchaseId}"
                            layoutParams = LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT
                            ).apply { topMargin = RewardsDashboardComponents.dp(context, 6f) }
                        }
                    )
                    heartsBox.addView(recRow)
                }

                state.heartHistory.forEachIndexed { idx, entry ->
                    if (idx > 0 || state.receipts.isNotEmpty()) {
                        heartsBox.addView(RewardsDashboardComponents.createHairlineDivider(context, 8f, 8f))
                    }
                    val histRow = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(0, RewardsDashboardComponents.dp(context, if (idx == 0 && state.receipts.isEmpty()) 10f else 0f), 0, 0)
                    }
                    histRow.addView(
                        RewardsDashboardComponents.createText(
                            context = context,
                            text = "${entry.actionLabel}  ·  ${entry.deltaLabel}",
                            sizeSp = T.BODY_SP,
                            colorHex = if (entry.isDeduction) pal.error else pal.green,
                            typeface = EverydayTropicalTheme.sansBold(context),
                            preserveColor = true
                        )
                    )
                    val extraSource = listOfNotNull(
                        entry.heartSource.takeIf { it.isNotBlank() }?.let { "Source: $it" },
                        entry.txId.takeIf { it.isNotBlank() }?.let { "Tx: $it" },
                        entry.currentInventoryLabel.takeIf { it.isNotBlank() }
                    ).joinToString("  ·  ")
                    if (extraSource.isNotBlank()) {
                        histRow.addView(
                            RewardsDashboardComponents.createText(
                                context = context,
                                text = extraSource,
                                sizeSp = T.METADATA_SP,
                                colorHex = pal.textSecondary,
                                typeface = EverydayTropicalTheme.sansRegular(context)
                            ).apply { setPadding(0, RewardsDashboardComponents.dp(context, 2f), 0, 0) }
                        )
                    }
                    if (entry.reason.isNotBlank()) {
                        histRow.addView(
                            RewardsDashboardComponents.createText(
                                context = context,
                                text = entry.reason,
                                sizeSp = T.SECONDARY_SP,
                                colorHex = pal.textSecondary,
                                typeface = EverydayTropicalTheme.sansRegular(context)
                            ).apply { setPadding(0, RewardsDashboardComponents.dp(context, 2f), 0, 0) }
                        )
                    }
                    if (entry.timestampLabel.isNotBlank()) {
                        histRow.addView(
                            RewardsDashboardComponents.createText(
                                context = context,
                                text = entry.timestampLabel,
                                sizeSp = T.METADATA_SP,
                                colorHex = pal.textSecondary,
                                typeface = EverydayTropicalTheme.sansRegular(context)
                            ).apply { setPadding(0, RewardsDashboardComponents.dp(context, 2f), 0, 0) }
                        )
                    }
                    heartsBox.addView(histRow)
                }
            }
        } else {
            heartsBox.addView(
                RewardsDashboardComponents.createText(
                    context = context,
                    text = "Heart history: No deductions or resets recorded yet.",
                    sizeSp = T.METADATA_SP,
                    colorHex = pal.textSecondary,
                    typeface = EverydayTropicalTheme.sansRegular(context)
                ).apply {
                    setPadding(0, RewardsDashboardComponents.dp(context, 6f), 0, 0)
                }
            )
        }
        card.addView(heartsBox)

        // Primary Gym Action Buttons (full-width >=48dp)
        if (state.isActiveNow) {
            card.addView(
                RewardsDashboardComponents.createTonalButton(
                    context = context,
                    label = "Submit Gym Proof",
                    primary = true,
                    accentHex = pal.green,
                    fullWidth = true
                ) {
                    callbacks.onShowGymProof(snapshot.targetGymActivity)
                }.apply {
                    tag = "rewards_gym_submit_proof"
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = RewardsDashboardComponents.dp(context, 10f) }
                }
            )
            card.addView(
                RewardsDashboardComponents.createTonalButton(
                    context = context,
                    label = "Deactivate Music Early",
                    primary = false,
                    accentHex = pal.error,
                    fullWidth = true
                ) {
                    AlertDialog.Builder(context)
                        .setTitle("Deactivate GYM Mode Early?")
                        .setMessage("This immediately revokes Samsung Music & Spotify access. Today's Gym workout proof obligation remains active.")
                        .setPositiveButton("Deactivate") { _, _ -> callbacks.onDeactivateGymModeEarly() }
                        .setNegativeButton("Keep Active", null)
                        .create()
                        .also {
                            it.show()
                            EverydayTropicalTheme.styleThemeDialog(context, it)
                        }
                }.apply {
                    tag = "rewards_gym_early_exit"
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = RewardsDashboardComponents.dp(context, 10f) }
                }
            )
        } else {
            val activateLabel = when (state.phase) {
                RewardsDashboardState.GymModePhase.READY -> "Activate Gym Mode"
                RewardsDashboardState.GymModePhase.WAITING_WINDOW -> "Opens at ${snapshot.gymTiming.activationAvailableFormatted}"
                RewardsDashboardState.GymModePhase.NOT_PLANNED -> "Plan Gym Session Above to Activate"
                RewardsDashboardState.GymModePhase.USED_TODAY -> "Gym Session Completed Today"
                RewardsDashboardState.GymModePhase.EXPIRED -> "Activation Window Closed"
                RewardsDashboardState.GymModePhase.NO_HEARTS -> "Locked (0 Hearts Remaining)"
                RewardsDashboardState.GymModePhase.ACTIVE -> "Gym Mode Active"
            }
            card.addView(
                RewardsDashboardComponents.createTonalButton(
                    context = context,
                    label = activateLabel,
                    primary = state.canActivateNow,
                    enabled = state.canActivateNow,
                    fullWidth = true
                ) {
                    if (state.canActivateNow) {
                        callbacks.onActivateGymMode(snapshot.todayGymActivityId) { res ->
                            Toast.makeText(context, res.message, Toast.LENGTH_LONG).show()
                            if (res.success) callbacks.onRequestRefresh()
                        }
                    }
                }.apply {
                    tag = "rewards_gym_activate_btn"
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = RewardsDashboardComponents.dp(context, 10f) }
                }
            )
        }

        // Expandable Gym Mode Policy Details
        card.addView(
            RewardsDashboardComponents.createTonalButton(
                context = context,
                label = if (detailsExpanded) "Hide Gym Mode Policy ▲" else "Gym Mode Policy Details ▼",
                primary = false,
                fullWidth = true
            ) {
                onToggleDetails()
            }.apply {
                tag = "rewards_gym_policy_toggle"
            }
        )
        if (detailsExpanded) {
            card.addView(
                RewardsDashboardComponents.createText(
                    context = context,
                    text = state.policyDetailsText,
                    sizeSp = T.SECONDARY_SP,
                    colorHex = pal.textSecondary,
                    typeface = EverydayTropicalTheme.sansRegular(context)
                ).apply {
                    val p = RewardsDashboardComponents.dp(context, 14f)
                    setPadding(p, p, p, p)
                    background = RewardsDashboardComponents.createSubSurfaceDrawable(context)
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = RewardsDashboardComponents.dp(context, 10f) }
                }
            )
        }

        return card
    }

    // ── Section G: Today's Point Activity (Vertical Timeline + Grouping) ──

    private fun buildPointActivitySection(
        context: Context,
        pal: EverydayTropicalTheme.TropicalPalette,
        compact: Boolean,
        items: List<RewardsDashboardState.PointActivityItem>,
        expandedGroups: Set<String>,
        onToggleGroup: (String) -> Unit,
        callbacks: Callbacks
    ): View {
        val card = createSectionCard(
            context = context,
            compact = compact,
            highlighted = false,
            tagName = "rewards_section_point_activity"
        )

        card.addView(TextView(context).apply {
            text = "Today's Point Activity"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, T.SECTION_HEADING_SP)
            typeface = EverydayTropicalTheme.serifBold(context)
            tag = "editorial_serif"
            setTextColor(Color.parseColor(pal.textPrimary))
            setPadding(0, 0, 0, RewardsDashboardComponents.dp(context, 4f))
        })
        card.addView(
            RewardsDashboardComponents.createText(
                context = context,
                text = "Verified, pending, and recorded score events from today.",
                sizeSp = T.SECONDARY_SP,
                colorHex = pal.textSecondary,
                typeface = EverydayTropicalTheme.sansRegular(context)
            ).apply {
                setPadding(0, 0, 0, RewardsDashboardComponents.dp(context, 14f))
            }
        )

        if (items.isEmpty()) {
            val emptyBox = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                val p = RewardsDashboardComponents.dp(context, 14f)
                setPadding(p, p, p, p)
                background = RewardsDashboardComponents.createSubSurfaceDrawable(context)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = RewardsDashboardComponents.dp(context, 14f) }
            }
            emptyBox.addView(
                RewardsDashboardComponents.createText(
                    context = context,
                    text = "No point events recorded today yet.",
                    sizeSp = T.BODY_SP,
                    colorHex = pal.textPrimary,
                    typeface = EverydayTropicalTheme.sansBold(context)
                )
            )
            emptyBox.addView(
                RewardsDashboardComponents.createText(
                    context = context,
                    text = "Completed check-ins, verified proofs, and penalties will appear here as they are logged.",
                    sizeSp = T.SECONDARY_SP,
                    colorHex = pal.textSecondary,
                    typeface = EverydayTropicalTheme.sansRegular(context)
                ).apply {
                    setPadding(0, RewardsDashboardComponents.dp(context, 4f), 0, 0)
                }
            )
            card.addView(emptyBox)
        } else {
            val groups = RewardsDashboardState.groupPointActivity(items)
            groups.forEachIndexed { idx, group ->
                val isLast = idx == groups.lastIndex
                val isExpanded = expandedGroups.contains(group.groupKey)

                val timelineRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                }

                // Vertical timeline rail + colored node
                val railCol = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        RewardsDashboardComponents.dp(context, 22f),
                        ViewGroup.LayoutParams.MATCH_PARENT
                    ).apply { rightMargin = RewardsDashboardComponents.dp(context, 10f) }
                }
                railCol.addView(View(context).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(Color.parseColor(if (group.isPositive) pal.green else pal.error))
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        RewardsDashboardComponents.dp(context, 11f),
                        RewardsDashboardComponents.dp(context, 11f)
                    ).apply { topMargin = RewardsDashboardComponents.dp(context, 6f) }
                })
                if (!isLast) {
                    railCol.addView(View(context).apply {
                        setBackgroundColor(RewardsDashboardComponents.withAlpha(pal.border, if (pal.isLight) 190 else 160))
                        layoutParams = LinearLayout.LayoutParams(
                            RewardsDashboardComponents.dp(context, 2f),
                            0,
                            1f
                        ).apply { topMargin = RewardsDashboardComponents.dp(context, 4f) }
                    })
                }
                timelineRow.addView(railCol)

                // Content column
                val contentCol = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        bottomMargin = RewardsDashboardComponents.dp(context, if (isLast) 12f else 16f)
                    }
                }

                // Title + Signed Points
                val titleLine = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.TOP
                }
                titleLine.addView(
                    RewardsDashboardComponents.createText(
                        context = context,
                        text = group.title,
                        sizeSp = T.BODY_SP,
                        colorHex = pal.textPrimary,
                        typeface = EverydayTropicalTheme.sansBold(context)
                    ).apply {
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    }
                )
                titleLine.addView(
                    RewardsDashboardComponents.createText(
                        context = context,
                        text = group.signedTotalPointsText,
                        sizeSp = T.BODY_SP,
                        colorHex = if (group.isPositive) pal.green else pal.error,
                        typeface = EverydayTropicalTheme.monoBold(context),
                        preserveColor = true,
                        extraLineSpacingDp = 0f
                    ).apply {
                        setPadding(RewardsDashboardComponents.dp(context, 10f), 0, 0, 0)
                    }
                )
                contentCol.addView(titleLine)

                // Status badge + Separate Timestamp row
                val metaLine = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, RewardsDashboardComponents.dp(context, 6f), 0, 0)
                }
                val statusTone = when (group.verificationStatus.lowercase(Locale.US)) {
                    "verified" -> RewardsDashboardState.StatusTone.SUCCESS
                    "pending", "provisional" -> RewardsDashboardState.StatusTone.WARNING
                    else -> RewardsDashboardState.StatusTone.NEUTRAL
                }
                metaLine.addView(RewardsDashboardComponents.createStatusPill(context, group.verificationStatus, statusTone))
                if (group.isGrouped) {
                    metaLine.addView(
                        RewardsDashboardComponents.createStatusPill(
                            context,
                            "${group.count} records",
                            RewardsDashboardState.StatusTone.GOLD
                        ).apply {
                            layoutParams = LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT
                            ).apply { leftMargin = RewardsDashboardComponents.dp(context, 8f) }
                        }
                    )
                }
                contentCol.addView(metaLine)

                if (group.timeRangeLabel.isNotBlank()) {
                    contentCol.addView(
                        RewardsDashboardComponents.createText(
                            context = context,
                            text = if (group.isGrouped) "Logged: ${group.timeRangeLabel}" else "Time: ${group.timeRangeLabel}",
                            sizeSp = T.METADATA_SP,
                            colorHex = pal.textSecondary,
                            typeface = EverydayTropicalTheme.sansRegular(context),
                            extraLineSpacingDp = 1f
                        ).apply {
                            setPadding(0, RewardsDashboardComponents.dp(context, 5f), 0, 0)
                        }
                    )
                }

                // Single entry vs grouped entries
                if (!group.isGrouped) {
                    val single = group.entries.first()
                    if (single.technicalExplanation.isNotBlank() && single.technicalExplanation != single.title) {
                        contentCol.addView(
                            RewardsDashboardComponents.createText(
                                context = context,
                                text = single.technicalExplanation,
                                sizeSp = T.SECONDARY_SP,
                                colorHex = pal.textSecondary,
                                typeface = EverydayTropicalTheme.sansRegular(context)
                            ).apply {
                                setPadding(0, RewardsDashboardComponents.dp(context, 5f), 0, 0)
                            }
                        )
                    }
                    contentCol.addView(
                        RewardsDashboardComponents.createTonalButton(
                            context = context,
                            label = "Inspect Event Audit",
                            primary = false,
                            fullWidth = false
                        ) {
                            callbacks.onOpenEventAudit(single.rawEvent)
                        }.apply {
                            layoutParams = LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT
                            ).apply { topMargin = RewardsDashboardComponents.dp(context, 8f) }
                        }
                    )
                } else {
                    contentCol.addView(
                        RewardsDashboardComponents.createText(
                            context = context,
                            text = group.summaryExplanation,
                            sizeSp = T.SECONDARY_SP,
                            colorHex = pal.textSecondary,
                            typeface = EverydayTropicalTheme.sansRegular(context)
                        ).apply {
                            setPadding(0, RewardsDashboardComponents.dp(context, 5f), 0, 0)
                        }
                    )
                    contentCol.addView(
                        RewardsDashboardComponents.createTonalButton(
                            context = context,
                            label = if (isExpanded) "Hide Individual Records ▲" else "Show All ${group.count} Records ▼",
                            primary = false,
                            accentHex = pal.accentGoldText,
                            fullWidth = true
                        ) {
                            onToggleGroup(group.groupKey)
                        }.apply {
                            tag = "rewards_activity_group_toggle_$idx"
                            layoutParams = LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT
                            ).apply { topMargin = RewardsDashboardComponents.dp(context, 8f) }
                        }
                    )

                    if (isExpanded) {
                        val subList = LinearLayout(context).apply {
                            orientation = LinearLayout.VERTICAL
                            val p = RewardsDashboardComponents.dp(context, 12f)
                            setPadding(p, p, p, p)
                            background = RewardsDashboardComponents.createSubSurfaceDrawable(context)
                            layoutParams = LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT
                            ).apply { topMargin = RewardsDashboardComponents.dp(context, 8f) }
                        }
                        group.entries.forEachIndexed { subIdx, entry ->
                            if (subIdx > 0) subList.addView(RewardsDashboardComponents.createHairlineDivider(context, 8f, 8f))
                            val entryRow = LinearLayout(context).apply {
                                orientation = LinearLayout.VERTICAL
                            }
                            val header = LinearLayout(context).apply {
                                orientation = LinearLayout.HORIZONTAL
                                gravity = Gravity.CENTER_VERTICAL
                            }
                            header.addView(
                                RewardsDashboardComponents.createText(
                                    context = context,
                                    text = buildString {
                                        append(entry.timestampLabel.ifBlank { "Record #${subIdx + 1}" })
                                        if (entry.recordId.isNotBlank()) append("  ·  ID: ${entry.recordId}")
                                    },
                                    sizeSp = T.METADATA_SP,
                                    colorHex = pal.textPrimary,
                                    typeface = EverydayTropicalTheme.sansBold(context)
                                ).apply {
                                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                                }
                            )
                            header.addView(
                                RewardsDashboardComponents.createText(
                                    context = context,
                                    text = entry.signedPointsText,
                                    sizeSp = T.SECONDARY_SP,
                                    colorHex = if (entry.isPositive) pal.green else pal.error,
                                    typeface = EverydayTropicalTheme.monoBold(context),
                                    preserveColor = true,
                                    extraLineSpacingDp = 0f
                                ).apply {
                                    setPadding(RewardsDashboardComponents.dp(context, 8f), 0, 0, 0)
                                }
                            )
                            entryRow.addView(header)

                            val detailText = entry.technicalExplanation.ifBlank { entry.description }
                            if (detailText.isNotBlank()) {
                                entryRow.addView(
                                    RewardsDashboardComponents.createText(
                                        context = context,
                                        text = detailText,
                                        sizeSp = T.SECONDARY_SP,
                                        colorHex = pal.textSecondary,
                                        typeface = EverydayTropicalTheme.sansRegular(context)
                                    ).apply {
                                        setPadding(0, RewardsDashboardComponents.dp(context, 4f), 0, 0)
                                    }
                                )
                            }
                            entryRow.addView(
                                RewardsDashboardComponents.createTonalButton(
                                    context = context,
                                    label = "Open Audit Record",
                                    primary = false,
                                    fullWidth = false
                                ) {
                                    callbacks.onOpenEventAudit(entry.rawEvent)
                                }.apply {
                                    layoutParams = LinearLayout.LayoutParams(
                                        ViewGroup.LayoutParams.WRAP_CONTENT,
                                        ViewGroup.LayoutParams.WRAP_CONTENT
                                    ).apply { topMargin = RewardsDashboardComponents.dp(context, 6f) }
                                }
                            )
                            subList.addView(entryRow)
                        }
                        contentCol.addView(subList)
                    }
                }

                timelineRow.addView(contentCol)
                card.addView(timelineRow)
            }
        }

        // Full-width View Full History action
        card.addView(
            RewardsDashboardComponents.createTonalButton(
                context = context,
                label = "View Full Point History",
                primary = false,
                accentHex = pal.accentGoldText,
                fullWidth = true
            ) {
                callbacks.onOpenFullPointsHistory()
            }.apply {
                tag = "rewards_view_full_history"
            }
        )

        return card
    }

    // ── Section H: Permissions & Enforcement (Clean Rows + Expandable Technical Details) ──

    private fun buildPermissionsSection(
        context: Context,
        pal: EverydayTropicalTheme.TropicalPalette,
        compact: Boolean,
        stackVertically: Boolean,
        state: RewardsDashboardState.PermissionsEnforcementState,
        techDetailsExpanded: Boolean,
        onToggleTechDetails: () -> Unit,
        callbacks: Callbacks
    ): View {
        val card = createSectionCard(
            context = context,
            compact = compact,
            highlighted = false,
            tagName = "rewards_section_permissions"
        )

        // Header
        card.addView(TextView(context).apply {
            text = "Permissions & Enforcement"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, T.SECTION_HEADING_SP)
            typeface = EverydayTropicalTheme.serifBold(context)
            tag = "editorial_serif"
            setTextColor(Color.parseColor(pal.textPrimary))
            setPadding(0, 0, 0, RewardsDashboardComponents.dp(context, 8f))
        })

        val overallRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = RewardsDashboardComponents.dp(context, 14f) }
        }
        overallRow.addView(RewardsDashboardComponents.createStatusPill(context, state.overallBadge, state.overallTone))
        card.addView(overallRow)

        // Row 1: App Usage Monitoring
        card.addView(
            buildPermissionRowCard(
                context = context,
                pal = pal,
                stackVertically = stackVertically,
                title = "App Usage Monitoring",
                statusLabel = state.appMonitoringStatusBadge,
                statusTone = state.appMonitoringStatusTone,
                explanation = state.appMonitoringSummary,
                actionLabel = "Choose Apps",
                actionAccentHex = null,
                actionTag = "rewards_choose_apps_btn"
            ) {
                callbacks.onChooseMonitoredApps()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = RewardsDashboardComponents.dp(context, 12f) }
            }
        )

        // Row 2: Accessibility & Enforcement
        card.addView(
            buildPermissionRowCard(
                context = context,
                pal = pal,
                stackVertically = stackVertically,
                title = "Accessibility Enforcement",
                statusLabel = state.enforcementStatusBadge,
                statusTone = state.enforcementStatusTone,
                explanation = state.enforcementShortExplanation,
                actionLabel = state.primaryEnforcementActionLabel,
                actionAccentHex = if (state.isInterrupted || !state.enforcementEnabled) pal.amber else null,
                actionTag = "rewards_enforcement_settings_btn"
            ) {
                callbacks.onOpenEnforcementSettings(state.opensUsageAccessSettings)
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = RewardsDashboardComponents.dp(context, 12f) }
            }
        )

        // Expandable Technical Details (grace window expiry timestamps, interruption log, service status)
        card.addView(
            RewardsDashboardComponents.createTonalButton(
                context = context,
                label = if (techDetailsExpanded) "Hide Technical Details ▲" else "Technical Enforcement Details ▼",
                primary = false,
                fullWidth = true
            ) {
                onToggleTechDetails()
            }.apply {
                tag = "rewards_permissions_tech_toggle"
            }
        )

        if (techDetailsExpanded) {
            card.addView(
                RewardsDashboardComponents.createText(
                    context = context,
                    text = state.technicalDetailsText,
                    sizeSp = T.SECONDARY_SP,
                    colorHex = pal.textSecondary,
                    typeface = EverydayTropicalTheme.sansRegular(context)
                ).apply {
                    tag = "rewards_permissions_tech_body"
                    val p = RewardsDashboardComponents.dp(context, 14f)
                    setPadding(p, p, p, p)
                    background = RewardsDashboardComponents.createSubSurfaceDrawable(context)
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = RewardsDashboardComponents.dp(context, 10f) }
                }
            )
        }

        return card
    }

    private fun buildPermissionRowCard(
        context: Context,
        pal: EverydayTropicalTheme.TropicalPalette,
        stackVertically: Boolean,
        title: String,
        statusLabel: String,
        statusTone: RewardsDashboardState.StatusTone,
        explanation: String,
        actionLabel: String,
        actionAccentHex: String?,
        actionTag: String,
        onAction: () -> Unit
    ): View {
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val p = RewardsDashboardComponents.dp(context, 14f)
            setPadding(p, p, p, p)
            background = RewardsDashboardComponents.createSubSurfaceDrawable(context)
        }

        val header = LinearLayout(context).apply {
            orientation = if (stackVertically) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity = if (stackVertically) Gravity.START else Gravity.CENTER_VERTICAL
        }
        header.addView(
            RewardsDashboardComponents.createText(
                context = context,
                text = title,
                sizeSp = T.CARD_TITLE_SP,
                colorHex = pal.textPrimary,
                typeface = EverydayTropicalTheme.sansBold(context)
            ).apply {
                layoutParams = if (stackVertically) {
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = RewardsDashboardComponents.dp(context, 6f)
                    }
                } else {
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        rightMargin = RewardsDashboardComponents.dp(context, 10f)
                    }
                }
            }
        )
        header.addView(RewardsDashboardComponents.createStatusPill(context, statusLabel, statusTone))
        box.addView(header)

        box.addView(
            RewardsDashboardComponents.createText(
                context = context,
                text = explanation,
                sizeSp = T.SECONDARY_SP,
                colorHex = pal.textSecondary,
                typeface = EverydayTropicalTheme.sansRegular(context)
            ).apply {
                setPadding(0, RewardsDashboardComponents.dp(context, 8f), 0, RewardsDashboardComponents.dp(context, 12f))
            }
        )

        box.addView(
            RewardsDashboardComponents.createTonalButton(
                context = context,
                label = actionLabel,
                primary = false,
                accentHex = actionAccentHex,
                fullWidth = true
            ) {
                onAction()
            }.apply {
                tag = actionTag
            }
        )

        return box
    }

    // ── Section I: Reward Path / Next Unlock (Clean Progress Card) ───────

    private fun buildRewardPathSection(
        context: Context,
        pal: EverydayTropicalTheme.TropicalPalette,
        compact: Boolean,
        state: RewardsDashboardState.RewardPathState,
        verifiedScore: Int,
        callbacks: Callbacks
    ): View {
        val card = createSectionCard(
            context = context,
            compact = compact,
            highlighted = false,
            tagName = "rewards_section_reward_path",
            bottomMarginDp = 12f
        )

        card.addView(TextView(context).apply {
            text = "Reward Path"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, T.SECTION_HEADING_SP)
            typeface = EverydayTropicalTheme.serifBold(context)
            tag = "editorial_serif"
            setTextColor(Color.parseColor(pal.textPrimary))
            setPadding(0, 0, 0, RewardsDashboardComponents.dp(context, 8f))
        })

        // Next reward name
        card.addView(
            RewardsDashboardComponents.createText(
                context = context,
                text = if (state.allUnlocked) state.nextUnlockTitle else "Next reward: ${state.nextUnlockTitle}",
                sizeSp = T.CARD_TITLE_SP,
                colorHex = pal.textPrimary,
                typeface = EverydayTropicalTheme.sansBold(context)
            )
        )
        card.addView(
            RewardsDashboardComponents.createText(
                context = context,
                text = state.nextUnlockSubtitle,
                sizeSp = T.SECONDARY_SP,
                colorHex = pal.textSecondary,
                typeface = EverydayTropicalTheme.sansRegular(context)
            ).apply {
                setPadding(0, RewardsDashboardComponents.dp(context, 4f), 0, RewardsDashboardComponents.dp(context, 14f))
            }
        )

        // Large, clear progress bar (12dp tall)
        val barTrack = FrameLayout(context).apply {
            background = GradientDrawable().apply {
                cornerRadius = RewardsDashboardComponents.dpF(context, 99f)
                setColor(RewardsDashboardComponents.withAlpha(pal.border, if (pal.isLight) 165 else 145))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                RewardsDashboardComponents.dp(context, 12f)
            ).apply { bottomMargin = RewardsDashboardComponents.dp(context, 14f) }
        }
        val pct = state.progressRatio.coerceIn(0f, 1f)
        val fillHost = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        if (pct > 0f) {
            fillHost.addView(View(context).apply {
                background = GradientDrawable().apply {
                    cornerRadius = RewardsDashboardComponents.dpF(context, 99f)
                    setColor(Color.parseColor(if (state.allUnlocked) pal.green else pal.accentGold))
                }
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, pct)
            })
        }
        if (pct < 1f) {
            fillHost.addView(View(context).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f - pct)
            })
        }
        barTrack.addView(fillHost)
        card.addView(barTrack)

        // Separate Current / Required / Remaining points facts
        val metricsBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val p = RewardsDashboardComponents.dp(context, 14f)
            setPadding(p, p, p, RewardsDashboardComponents.dp(context, 6f))
            background = RewardsDashboardComponents.createSubSurfaceDrawable(context)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = RewardsDashboardComponents.dp(context, 14f) }
        }
        metricsBox.addView(
            RewardsDashboardComponents.createDetailFactRow(
                context = context,
                label = "Current ${state.unitLabel}",
                value = "${RewardsDashboardState.formatWholeNumber(state.currentProgress)} ${state.unitLabel}",
                monospaceValue = true
            )
        )
        metricsBox.addView(
            RewardsDashboardComponents.createDetailFactRow(
                context = context,
                label = "Required ${state.unitLabel}",
                value = "${RewardsDashboardState.formatWholeNumber(state.requiredTarget)} ${state.unitLabel}",
                monospaceValue = true
            )
        )
        metricsBox.addView(
            RewardsDashboardComponents.createDetailFactRow(
                context = context,
                label = "Remaining ${state.unitLabel}",
                value = if (state.remainingAmount > 0) {
                    "${RewardsDashboardState.formatWholeNumber(state.remainingAmount)} ${state.unitLabel}"
                } else {
                    "Target met"
                },
                valueColorHex = if (state.remainingAmount == 0) pal.green else pal.accentGoldText,
                monospaceValue = true,
                bottomMarginDp = 6f
            )
        )
        card.addView(metricsBox)

        // Full-width View Reward Details CTA
        card.addView(
            RewardsDashboardComponents.createTonalButton(
                context = context,
                label = "View Reward Details",
                primary = false,
                accentHex = pal.accentGoldText,
                fullWidth = true
            ) {
                RewardsDashboardComponents.showRewardPathDetailsModal(
                    context = context,
                    pathState = state,
                    verifiedScore = verifiedScore,
                    onTestAppAccess = callbacks.onTestAppAccess
                )
            }.apply {
                tag = "rewards_view_path_details"
            }
        )

        return card
    }

    // ── Purchase & Refund Confirmations ───────────────────────────────────

    private fun confirmAndPurchase(
        context: Context,
        product: RewardsDashboardState.MarketplaceProductItem,
        callbacks: Callbacks,
        onPurchaseStarted: () -> Unit,
        onPurchaseFinished: (Boolean, JSONObject) -> Unit
    ) {
        val unit = if (product.priceCoins == 1) "Coin" else "Coins"
        val accessDetail = if (product.kind == RewardsDashboardState.ProductKind.GYM_HEART) {
            "1 Purchased Gym Mode Heart (persists across Monday resets)"
        } else {
            "${product.durationLabel} access"
        }
        var submitted = false
        val dlg = AlertDialog.Builder(context)
            .setTitle("Purchase ${product.name}?")
            .setMessage("Spend ${product.priceCoins} $unit for $accessDetail?")
            .setPositiveButton("Purchase") { d, _ ->
                if (submitted) return@setPositiveButton
                submitted = true
                (d as? AlertDialog)?.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = false
                onPurchaseStarted()
                callbacks.onPurchaseProduct(product) { res ->
                    Handler(Looper.getMainLooper()).post {
                        val ok = res.optBoolean("success", false)
                        val msg = res.optString(
                            "message",
                            res.optString("error", if (ok) "Purchased ${product.name}" else "Purchase failed")
                        )
                        Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                        onPurchaseFinished(ok, res)
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .create()
        dlg.show()
        EverydayTropicalTheme.styleThemeDialog(context, dlg)
    }

    private fun confirmAndRefund(
        context: Context,
        pkg: RewardsDashboardState.PurchasedPackageItem,
        callbacks: Callbacks,
        onSuccess: () -> Unit
    ) {
        AlertDialog.Builder(context)
            .setTitle("Refund ${pkg.productName}?")
            .setMessage("Return this unused package and restore your Coins?")
            .setPositiveButton("Refund") { _, _ ->
                callbacks.onRefundPurchase(pkg) { res ->
                    Handler(Looper.getMainLooper()).post {
                        val ok = res.optBoolean("success", false)
                        val msg = res.optString("message", res.optString("error", if (ok) "Package refunded" else "Refund failed"))
                        Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                        if (ok) onSuccess()
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .create()
            .also {
                it.show()
                EverydayTropicalTheme.styleThemeDialog(context, it)
            }
    }

    /** Convenience helper to open Android Accessibility or Usage Access Settings cleanly. */
    fun openEnforcementSettings(context: Context, openUsageAccess: Boolean) {
        try {
            val action = if (openUsageAccess) {
                Settings.ACTION_USAGE_ACCESS_SETTINGS
            } else {
                Settings.ACTION_ACCESSIBILITY_SETTINGS
            }
            context.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
        }
    }
}
