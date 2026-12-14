package com.strictrecords.app

import android.content.Context
import android.content.res.Configuration
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RewardsDashboardTest {

    private lateinit var context: Context

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        EverydayTropicalTheme.setMode(context, EverydayTropicalTheme.ThemeMode.DARK_TROPICAL_MONSOON)
    }

    // ── 1. Zero Coins ─────────────────────────────────────────────────────

    @Test
    fun zeroCoins_hidesDebtAndShowsConversionRuleSeparatelyFromPoints() {
        val wallet = CoinsMarketplaceManager.CoinWallet.calculate(
            currentEligiblePointsBalance = 95,
            conversionThresholdPoints = 150,
            lifetimeCoinsSpent = 0
        )
        val hero = RewardsDashboardState.buildCoinsHeroState(
            wallet = wallet,
            syncState = RewardsDashboardState.MarketplaceSyncState.SYNCED,
            historyCount = 0
        )

        assertEquals(0, hero.availableCoins)
        assertEquals(95, hero.eligiblePointsBalance)
        assertEquals(55, hero.pointsToNextCoin)
        assertEquals("150 eligible points = 1 Coin", hero.conversionRuleText)
        assertFalse(hero.hasCoinDebt)
        assertNull(hero.debtNotice)

        val root = RewardsDashboardUi.createView(
            context,
            sampleSnapshot(coinsHero = hero),
            RewardsDashboardUi.Callbacks(autoLiveRefresh = false)
        )
        assertNull(root.findViewWithTag<View>("rewards_coin_debt_notice"))
        val texts = collectTexts(root)
        assertTrue(texts.any { it == "0" })
        assertTrue(texts.any { it.contains("95 pts") })
        assertTrue(texts.any { it.contains("150 eligible points = 1 Coin") })
    }

    // ── 2. Positive Coin Balance ──────────────────────────────────────────

    @Test
    fun positiveCoinBalance_displaysAvailableCoinsAndEnablesAffordableProducts() {
        val wallet = CoinsMarketplaceManager.CoinWallet.calculate(
            currentEligiblePointsBalance = 620,
            conversionThresholdPoints = 150,
            lifetimeCoinsSpent = 1
        )
        val overview = sampleOverviewJson(availablePoints = 620, spent = 1)
        val hero = RewardsDashboardState.buildCoinsHeroState(wallet, RewardsDashboardState.MarketplaceSyncState.SYNCED, 2)
        val products = RewardsDashboardState.extractMarketplaceProducts(overview, wallet, isOffline = false)

        assertEquals(3, hero.availableCoins)
        assertEquals(620, hero.eligiblePointsBalance)
        assertFalse(hero.hasCoinDebt)
        assertEquals(3, products.size)
        assertTrue(products[0].canPurchase) // YouTube 1 Coin
        assertTrue(products[1].canPurchase) // Instagram 2 Coins
        assertTrue(products[2].canPurchase) // Social Combo 3 Coins
    }

    // ── 3. Coin Debt ──────────────────────────────────────────────────────

    @Test
    fun coinDebt_isShownOnlyWhenPositiveAndBlocksMarketplacePurchases() {
        val wallet = CoinsMarketplaceManager.CoinWallet.calculate(
            currentEligiblePointsBalance = 150,
            conversionThresholdPoints = 150,
            lifetimeCoinsSpent = 3
        )
        val hero = RewardsDashboardState.buildCoinsHeroState(wallet, RewardsDashboardState.MarketplaceSyncState.SYNCED, 1)
        val products = RewardsDashboardState.extractMarketplaceProducts(sampleOverviewJson(150, 3), wallet, isOffline = false)

        assertEquals(0, hero.availableCoins)
        assertEquals(2, hero.coinDebt)
        assertTrue(hero.hasCoinDebt)
        assertNotNull(hero.debtNotice)
        assertTrue(hero.debtNotice!!.contains("2 Coins"))
        assertTrue(products.all { !it.canPurchase && it.unavailableReason!!.contains("Clear 2 Coin debt") })

        val root = RewardsDashboardUi.createView(
            context,
            sampleSnapshot(coinsHero = hero, products = products),
            RewardsDashboardUi.Callbacks(autoLiveRefresh = false)
        )
        val debtView = root.findViewWithTag<TextView>("rewards_coin_debt_notice")
        assertNotNull(debtView)
        assertTrue(debtView!!.text.toString().contains("Coin debt: 2 Coins"))
    }

    // ── 4. Marketplace Synchronization States ─────────────────────────────

    @Test
    fun marketplaceSyncState_resolvesSyncedSyncingOfflineAndPendingAccurately() {
        val okOverview = sampleOverviewJson(300, 0)
        val failOverview = JSONObject().put("success", false).put("products", JSONArray())

        assertEquals(
            RewardsDashboardState.MarketplaceSyncState.SYNCING,
            RewardsDashboardState.resolveMarketplaceSyncState(isFetching = true, overview = okOverview, lastFetchSucceeded = true)
        )
        assertEquals(
            RewardsDashboardState.MarketplaceSyncState.SYNC_PENDING,
            RewardsDashboardState.resolveMarketplaceSyncState(isFetching = false, overview = okOverview, lastFetchSucceeded = true, hasPendingLocalChanges = true)
        )
        assertEquals(
            RewardsDashboardState.MarketplaceSyncState.SYNCED,
            RewardsDashboardState.resolveMarketplaceSyncState(isFetching = false, overview = okOverview, lastFetchSucceeded = true)
        )
        assertEquals(
            RewardsDashboardState.MarketplaceSyncState.OFFLINE,
            RewardsDashboardState.resolveMarketplaceSyncState(isFetching = false, overview = failOverview, lastFetchSucceeded = false)
        )
    }

    // ── 5. Insufficient Coin Purchase ─────────────────────────────────────

    @Test
    fun insufficientCoins_disablesPurchaseAndReportsExactShortfall() {
        val wallet = CoinsMarketplaceManager.CoinWallet.calculate(
            currentEligiblePointsBalance = 160,
            conversionThresholdPoints = 150,
            lifetimeCoinsSpent = 0
        ) // 1 Coin available
        val products = RewardsDashboardState.extractMarketplaceProducts(sampleOverviewJson(160, 0), wallet, isOffline = false)

        assertTrue(products[0].canPurchase) // YouTube = 1 Coin
        assertFalse(products[1].canPurchase) // Instagram = 2 Coins
        assertEquals("Need 1 more Coin", products[1].unavailableReason)
        assertFalse(products[2].canPurchase) // Social Combo = 3 Coins
        assertEquals("Need 2 more Coins", products[2].unavailableReason)
    }

    // ── 6. Eligible YouTube Reward ────────────────────────────────────────

    @Test
    fun eligibleYouTubeReward_enablesClaimButtonsAndDisplaysRequirements() {
        val policy = sampleYouTubePolicy(
            currentScore = 88,
            requiredScore = 80,
            canClaimPoints = true,
            canClaimScheduled = true,
            tamperingLocked = false
        )
        val state = RewardsDashboardState.buildRewardEligibilityState(
            policy = policy,
            policyState = YouTubeRewardManager.PolicySyncState.POLICY_VERIFIED,
            isYouTubeActive = false,
            activeRemainingSeconds = 0,
            fallbackVerifiedScore = 88
        )

        assertEquals("ELIGIBLE", state.statusBadge)
        assertTrue(state.canClaimPoints)
        assertTrue(state.canClaimScheduled)
        assertEquals("88 / 80 pts", state.pointsRequirementText)

        val root = RewardsDashboardUi.createView(
            context,
            sampleSnapshot(rewardEligibility = state),
            RewardsDashboardUi.Callbacks(autoLiveRefresh = false)
        )
        assertNotNull(root.findViewWithTag<View>("rewards_claim_yt_scheduled"))
        assertNotNull(root.findViewWithTag<View>("rewards_claim_yt_points"))
    }

    // ── 7. Ineligible YouTube Reward & Tampering Lock ─────────────────────

    @Test
    fun ineligibleYouTubeReward_explainsReasonAndHidesClaimButtons() {
        val lowScorePolicy = sampleYouTubePolicy(
            currentScore = 52,
            requiredScore = 80,
            canClaimPoints = false,
            canClaimScheduled = false,
            tamperingLocked = false,
            reason = "Earn 28 more verified pts to unlock."
        )
        val lowState = RewardsDashboardState.buildRewardEligibilityState(
            policy = lowScorePolicy,
            policyState = YouTubeRewardManager.PolicySyncState.POLICY_VERIFIED,
            isYouTubeActive = false,
            activeRemainingSeconds = 0,
            fallbackVerifiedScore = 52
        )
        assertEquals("NOT ELIGIBLE", lowState.statusBadge)
        assertFalse(lowState.canClaimPoints)
        assertFalse(lowState.canClaimScheduled)
        assertTrue(lowState.conciseSummary.contains("28"))

        val lockedPolicy = sampleYouTubePolicy(
            currentScore = 90,
            requiredScore = 80,
            canClaimPoints = true,
            canClaimScheduled = true,
            tamperingLocked = true
        )
        val lockedState = RewardsDashboardState.buildRewardEligibilityState(
            policy = lockedPolicy,
            policyState = YouTubeRewardManager.PolicySyncState.POLICY_VERIFIED,
            isYouTubeActive = false,
            activeRemainingSeconds = 0,
            fallbackVerifiedScore = 90
        )
        assertTrue(lockedState.hasTamperingLock)
        assertFalse(lockedState.canClaimPoints)
        assertFalse(lockedState.canClaimScheduled)
        assertTrue(lockedState.statusBadge.startsWith("LOCKED"))
    }

    // ── 8. Gym Mode Scheduled and Unscheduled States ──────────────────────

    @Test
    fun gymMode_handlesScheduledReadyUnscheduledActiveAndZeroHeartsStates() {
        val timing = GymModeRules.calculateTiming("18:00", "2026-12-04", "Asia/Kolkata")

        val ready = RewardsDashboardState.buildGymModeState(
            nowMs = timing.activationAvailableMs + 60_000L,
            timing = timing,
            isPlannedToday = true,
            planReason = "",
            activeSession = null,
            isMusicActive = false,
            isAlreadyUsedToday = false,
            heartsRemaining = 3,
            livesRemaining = 3,
            syncStatus = "SYNCED",
            nextResetLabel = "Mon, Dec 7"
        )
        assertEquals(RewardsDashboardState.GymModePhase.READY, ready.phase)
        assertTrue(ready.canActivateNow)
        assertEquals(3, ready.heartsRemaining)

        val unscheduled = RewardsDashboardState.buildGymModeState(
            nowMs = timing.activationAvailableMs + 60_000L,
            timing = timing,
            isPlannedToday = false,
            planReason = "Marked rest day today.",
            activeSession = null,
            isMusicActive = false,
            isAlreadyUsedToday = false,
            heartsRemaining = 3,
            livesRemaining = 3,
            syncStatus = "",
            nextResetLabel = "Mon, Dec 7"
        )
        assertEquals(RewardsDashboardState.GymModePhase.NOT_PLANNED, unscheduled.phase)
        assertEquals("UNSCHEDULED", unscheduled.statusBadge)
        assertFalse(unscheduled.canActivateNow)

        val lockedZeroHearts = RewardsDashboardState.buildGymModeState(
            nowMs = timing.activationAvailableMs + 60_000L,
            timing = timing,
            isPlannedToday = true,
            planReason = "",
            activeSession = null,
            isMusicActive = false,
            isAlreadyUsedToday = false,
            heartsRemaining = 0,
            livesRemaining = 0,
            syncStatus = "",
            nextResetLabel = "Mon, Dec 7"
        )
        assertEquals(RewardsDashboardState.GymModePhase.NO_HEARTS, lockedZeroHearts.phase)
        assertFalse(lockedZeroHearts.canActivateNow)
    }

    // ── 9. Completed and Incomplete Streaks ───────────────────────────────

    @Test
    fun streakMilestones_accuratelyCompute7_14_30DayProgressWithoutFabricatedRewards() {
        val mid = RewardsDashboardState.buildStreakMilestones(15)
        assertEquals(3, mid.size)
        assertTrue(mid[0].achieved)
        assertEquals("7/7", mid[0].progressText)
        assertTrue(mid[1].achieved)
        assertEquals("14/14", mid[1].progressText)
        assertFalse(mid[2].achieved)
        assertEquals("15/30", mid[2].progressText)
        assertEquals("15d left", mid[2].statusText)
        assertTrue(mid.all { it.configuredRewardText == null })

        val zero = RewardsDashboardState.buildStreakMilestones(0)
        assertTrue(zero.none { it.achieved })
        assertEquals("0/7", zero[0].progressText)
    }

    // ── 10. Positive and Negative Points Transactions ─────────────────────

    @Test
    fun pointActivity_ordersNewestFirstAndPreservesPositiveAndNegativeSigns() {
        val events = JSONArray().apply {
            put(JSONObject().apply {
                put("timestamp", "2026-12-04T09:15:00")
                put("event_type", "HOURLY_CHECKIN")
                put("description", "9:00 AM Focus Block verified")
                put("points", 15)
                put("verification_status", "VERIFIED")
            })
            put(JSONObject().apply {
                put("timestamp", "2026-12-04T11:30:00")
                put("event_type", "PENALTY")
                put("description", "Missed hourly checkpoint")
                put("points", -10)
            })
        }
        val items = RewardsDashboardState.extractPointActivity(events, maxItems = 5)
        assertEquals(2, items.size)
        assertEquals("-10 pts", items[0].signedPointsText)
        assertFalse(items[0].isPositive)
        assertEquals("Recorded", items[0].verificationStatus)
        assertEquals("+15 pts", items[1].signedPointsText)
        assertTrue(items[1].isPositive)
        assertEquals("Verified", items[1].verificationStatus)
    }

    // ── 11. Permission Granted and Denied / Interrupted States ────────────

    @Test
    fun permissionsAndEnforcement_reflectGrantedDeniedAndInterruptedStates() {
        val okGrace = AccessibilityGraceManager.AccessibilityStatus(
            statusText = "Accessibility enforcement active",
            isInterrupted = false,
            interruptedAtWallMs = 0L,
            graceDeadlineWallMs = 0L,
            remainingGraceMs = 0L,
            confirmedUsageDurationMs = 0L,
            recordedPenaltyPoints = 0,
            canOpenAccessibilitySettings = false
        )
        val granted = RewardsDashboardState.buildPermissionsEnforcementState(
            hasUsageAccess = true,
            monitoringSummary = "Monitoring 3 apps",
            accessibilityEnabled = true,
            accessibilityConnected = true,
            graceStatus = okGrace
        )
        assertEquals("ACTIVE", granted.overallBadge)
        assertTrue(granted.appMonitoringEnabled)
        assertTrue(granted.enforcementEnabled)

        val deniedGrace = okGrace.copy(
            statusText = "Accessibility interrupted",
            isInterrupted = true,
            interruptedAtWallMs = 1_700_000_000_000L,
            graceDeadlineWallMs = 1_700_000_300_000L,
            recordedPenaltyPoints = 5,
            missingAccessType = AccessibilityGraceManager.MISSING_TYPE_USAGE_ACCESS
        )
        val denied = RewardsDashboardState.buildPermissionsEnforcementState(
            hasUsageAccess = false,
            monitoringSummary = "Usage access required",
            accessibilityEnabled = false,
            accessibilityConnected = false,
            graceStatus = deniedGrace
        )
        assertEquals("INTERRUPTED", denied.overallBadge)
        assertFalse(denied.appMonitoringEnabled)
        assertFalse(denied.enforcementEnabled)
        assertTrue(denied.opensUsageAccessSettings)
        assertEquals("Usage Access", denied.primaryEnforcementActionLabel)
        assertTrue(denied.lastVerificationOrInterruptionText.contains("Penalties: 5 pt(s)"))
    }

    // ── 12. Offline and Reconnecting States ───────────────────────────────

    @Test
    fun offlineAndReconnectingStates_blockOfflinePurchasesAndInformUser() {
        val wallet = CoinsMarketplaceManager.CoinWallet.calculate(300, 150, 0)
        val products = RewardsDashboardState.extractMarketplaceProducts(sampleOverviewJson(300, 0), wallet, isOffline = true)
        assertTrue(products.all { !it.canPurchase && it.unavailableReason == "Reconnect to purchase" })

        val ytOffline = RewardsDashboardState.buildRewardEligibilityState(
            policy = null,
            policyState = YouTubeRewardManager.PolicySyncState.POLICY_UNAVAILABLE,
            isYouTubeActive = false,
            activeRemainingSeconds = 0,
            fallbackVerifiedScore = 82
        )
        assertEquals("OFFLINE", ytOffline.statusBadge)
        assertTrue(ytOffline.isOfflineOrStale)
        assertFalse(ytOffline.canClaimPoints)

        val ytStale = RewardsDashboardState.buildRewardEligibilityState(
            policy = sampleYouTubePolicy(85, 80, canClaimPoints = true, canClaimScheduled = false, tamperingLocked = false),
            policyState = YouTubeRewardManager.PolicySyncState.POLICY_STALE,
            isYouTubeActive = false,
            activeRemainingSeconds = 0,
            fallbackVerifiedScore = 85
        )
        assertEquals("RECONNECT", ytStale.statusBadge)
        assertTrue(ytStale.isOfflineOrStale)
        assertFalse(ytStale.canClaimPoints)
    }

    // ── 13. Dark Mode Inflation & Section Order ───────────────────────────

    @Test
    fun darkMode_rendersAllNineOrderedSectionsWithoutNestedScrollViews() {
        EverydayTropicalTheme.setMode(context, EverydayTropicalTheme.ThemeMode.DARK_TROPICAL_MONSOON)
        val root = RewardsDashboardUi.createView(
            context,
            sampleSnapshot(),
            RewardsDashboardUi.Callbacks(autoLiveRefresh = false)
        ) as ViewGroup

        assertFalse(EverydayTropicalTheme.isLight(context))
        assertFalse("Root must not contain nested ScrollViews", containsScrollView(root))

        val orderedTags = listOf(
            "rewards_section_header",
            "rewards_section_coins_hero",
            "rewards_section_marketplace",
            "rewards_section_eligibility",
            "rewards_section_gym_mode",
            "rewards_section_streaks",
            "rewards_section_point_activity",
            "rewards_section_permissions",
            "rewards_section_reward_path"
        )
        orderedTags.forEach { tag ->
            assertNotNull("Expected section tag $tag", root.findViewWithTag<View>(tag))
        }
    }

    // ── 14. Light Mode Inflation & Palette Verification ───────────────────

    @Test
    fun lightMode_rendersWithSummerDayPaletteCleanly() {
        EverydayTropicalTheme.setMode(context, EverydayTropicalTheme.ThemeMode.LIGHT_SUMMER_DAY)
        val pal = EverydayTropicalTheme.palette(context)
        assertTrue(pal.isLight)
        assertEquals("#F5EFE3", pal.bg)

        val root = RewardsDashboardUi.createView(
            context,
            sampleSnapshot(),
            RewardsDashboardUi.Callbacks(autoLiveRefresh = false)
        )
        assertNotNull(root.findViewWithTag<View>("rewards_section_coins_hero"))
        assertNotNull(root.findViewWithTag<View>("rewards_section_reward_path"))
    }

    // ── 15. Small Screen Layout (320dp Width) ─────────────────────────────

    @Test
    fun smallScreenLayout_measuresAndLaysOutCleanlyAt320dpWidth() {
        val config = Configuration(context.resources.configuration).apply {
            screenWidthDp = 320
            screenHeightDp = 568
        }
        val compactContext = context.createConfigurationContext(config)
        val root = RewardsDashboardUi.createView(
            compactContext,
            sampleSnapshot(),
            RewardsDashboardUi.Callbacks(autoLiveRefresh = false)
        )

        val widthPx = (320 * compactContext.resources.displayMetrics.density).toInt()
        root.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        root.layout(0, 0, root.measuredWidth, root.measuredHeight)

        assertEquals(widthPx, root.measuredWidth)
        assertTrue(root.measuredHeight > 0)
        assertFalse(containsScrollView(root))
    }

    // ── 16. Default Font Scale: Typography Hierarchy & >=48dp Touch Targets ──

    @Test
    fun defaultFontScale_enforcesMinimum13spTypographyAnd48dpTouchTargets() {
        val root = RewardsDashboardUi.createView(
            context,
            sampleSnapshot(),
            RewardsDashboardUi.Callbacks(autoLiveRefresh = false)
        )
        val density = context.resources.displayMetrics.density
        val scaledDensity = context.resources.displayMetrics.scaledDensity
        val textViews = collectTextViews(root)
        assertTrue(textViews.isNotEmpty())

        // Every single TextView across all 9 sections must be >= 13sp
        textViews.forEach { tv ->
            val sp = tv.textSize / scaledDensity
            assertTrue(
                "Expected >= 13sp for '${tv.text}', got ${sp}sp",
                sp >= 12.9f
            )
        }

        // Verify typography hierarchy
        val pageTitle = textViews.first { it.text.toString() == "Rewards" }
        assertTrue("Page title should be 24-26sp", pageTitle.textSize / scaledDensity in 24f..26.5f)

        val marketplaceHeading = textViews.first { it.text.toString() == "Coins Marketplace" }
        assertTrue("Section heading should be 19-21sp", marketplaceHeading.textSize / scaledDensity in 19f..21.5f)

        val coinsBalance = textViews.first { it.text.toString() == "2" }
        assertTrue("Hero balance should be >= 26sp", coinsBalance.textSize / scaledDensity >= 26f)

        // Verify >= 48dp minimum touch targets on primary buttons & header icon buttons
        val min48Px = (48f * density).toInt() - 1
        listOf(
            "rewards_header_notifications",
            "rewards_header_profile",
            "rewards_view_coin_history",
            "rewards_marketplace_refresh_btn",
            "rewards_view_marketplace_btn",
            "rewards_yt_policy_toggle",
            "rewards_gym_activate_btn",
            "rewards_choose_apps_btn",
            "rewards_enforcement_settings_btn",
            "rewards_permissions_tech_toggle",
            "rewards_view_path_details"
        ).forEach { tag ->
            val v = root.findViewWithTag<View>(tag)
            assertNotNull("Missing interactive control $tag", v)
            val h = if (v is TextView) v.minHeight else v!!.minimumHeight
            assertTrue("Control $tag minHeight ($h px) should be >= 48dp ($min48Px px)", h >= min48Px)
        }
    }

    // ── 17. Increased Android Font Scale (1.4f) ───────────────────────────

    @Test
    fun increasedFontScale_stacksVerticallyAndMeasuresCleanlyWithoutSingleLineClipping() {
        val config = Configuration(context.resources.configuration).apply {
            screenWidthDp = 360
            screenHeightDp = 720
            fontScale = 1.4f
        }
        val largeFontContext = context.createConfigurationContext(config)
        assertTrue(RewardsDashboardComponents.shouldStackVertically(largeFontContext, compact = false))

        val root = RewardsDashboardUi.createView(
            largeFontContext,
            sampleSnapshot(),
            RewardsDashboardUi.Callbacks(autoLiveRefresh = false)
        )
        val widthPx = (360 * largeFontContext.resources.displayMetrics.density).toInt()
        root.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        root.layout(0, 0, root.measuredWidth, root.measuredHeight)

        assertEquals(widthPx, root.measuredWidth)
        assertTrue(root.measuredHeight > 0)
        assertFalse(containsScrollView(root))

        // Verify body/secondary texts do not force maxLines == 1
        val textViews = collectTextViews(root)
        val forcedSingleLineLongTexts = textViews.filter { it.text.length > 25 && it.maxLines == 1 }
        assertTrue("Long text should wrap naturally instead of forcing 1 line", forcedSingleLineLongTexts.isEmpty())
    }

    // ── 18. Dark & Light Mode Card Surface Opacity / Contrast ─────────────

    @Test
    fun darkAndLightModes_useNearOpaqueHighContrastSurfacesForTextHeavyCards() {
        EverydayTropicalTheme.setMode(context, EverydayTropicalTheme.ThemeMode.DARK_TROPICAL_MONSOON)
        val darkPal = EverydayTropicalTheme.palette(context)
        val darkAlpha = android.graphics.Color.alpha(RewardsDashboardComponents.readableCardSurfaceColor(darkPal))
        assertTrue("Dark card surface must be near-opaque (>=235), got $darkAlpha", darkAlpha >= 235)

        EverydayTropicalTheme.setMode(context, EverydayTropicalTheme.ThemeMode.LIGHT_SUMMER_DAY)
        val lightPal = EverydayTropicalTheme.palette(context)
        val lightAlpha = android.graphics.Color.alpha(RewardsDashboardComponents.readableCardSurfaceColor(lightPal))
        assertTrue("Light card surface must be near-opaque (>=240), got $lightAlpha", lightAlpha >= 240)
    }

    // ── 19. Large Point Balances & Long Descriptions ──────────────────────

    @Test
    fun largePointBalancesAndLongDescriptions_renderSeparatelyAndWrapCleanly() {
        val wallet = CoinsMarketplaceManager.CoinWallet.calculate(
            currentEligiblePointsBalance = 12_450,
            conversionThresholdPoints = 150,
            lifetimeCoinsSpent = 0
        )
        val hero = RewardsDashboardState.buildCoinsHeroState(wallet, RewardsDashboardState.MarketplaceSyncState.SYNCED, 14)
        val longReason = "You need to complete your remaining evening study checkpoints and keep Accessibility enforcement uninterrupted before claiming today's 20-minute YouTube reward."
        val elig = RewardsDashboardState.buildRewardEligibilityState(
            policy = sampleYouTubePolicy(65, 80, canClaimPoints = false, canClaimScheduled = false, tamperingLocked = false, reason = longReason),
            policyState = YouTubeRewardManager.PolicySyncState.POLICY_VERIFIED,
            isYouTubeActive = false,
            activeRemainingSeconds = 0,
            fallbackVerifiedScore = 65
        )
        val root = RewardsDashboardUi.createView(
            context,
            sampleSnapshot(coinsHero = hero, rewardEligibility = elig),
            RewardsDashboardUi.Callbacks(autoLiveRefresh = false)
        )
        val texts = collectTexts(root)
        assertTrue(texts.any { it == "83" }) // 12,450 / 150 = 83 Coins
        assertTrue(texts.any { it == "12,450 pts" }) // Eligible points separate and formatted
        assertTrue(texts.any { it.contains(longReason) })
    }

    // ── 20. Offline Marketplace Clear Status & Explanation ────────────────

    @Test
    fun offlineMarketplace_displaysReadableStatusExplanationAndRefreshAction() {
        val wallet = CoinsMarketplaceManager.CoinWallet.calculate(300, 150, 0)
        val offlineHero = RewardsDashboardState.buildCoinsHeroState(wallet, RewardsDashboardState.MarketplaceSyncState.OFFLINE, 0)
        var refreshTapped = false
        val root = RewardsDashboardUi.createView(
            context,
            sampleSnapshot(coinsHero = offlineHero, products = emptyList()),
            RewardsDashboardUi.Callbacks(
                autoLiveRefresh = false,
                onRefreshMarketplace = { refreshTapped = true }
            )
        )
        val offlineNotice = root.findViewWithTag<TextView>("rewards_marketplace_offline_notice")
        assertNotNull("Offline marketplace must explain connection requirement", offlineNotice)
        assertTrue(offlineNotice!!.text.toString().contains("working connection"))

        val refreshBtn = root.findViewWithTag<View>("rewards_marketplace_refresh_btn")
        assertNotNull(refreshBtn)
        refreshBtn!!.performClick()
        assertTrue(refreshTapped)
    }

    // ── 21. Empty Activity History ────────────────────────────────────────

    @Test
    fun emptyActivityHistory_rendersClearReadableEmptyMessage() {
        val root = RewardsDashboardUi.createView(
            context,
            sampleSnapshot(pointActivity = emptyList()),
            RewardsDashboardUi.Callbacks(autoLiveRefresh = false)
        )
        val texts = collectTexts(root)
        assertTrue(texts.any { it.contains("No point events recorded today yet") })
    }

    // ── 22. Repetitive Activity Grouping & Technical Label Humanization ───

    @Test
    fun repetitiveAccessibilityPenalties_humanizeGroupVisuallyAndPreserveEveryIndividualRecord() {
        val events = JSONArray().apply {
            put(JSONObject().apply {
                put("id", "ev_101")
                put("timestamp", "2026-12-04T10:01:00")
                put("event_type", "ACCESSIBILITY_INTERRUPTION_PENALTY")
                put("description", "Accessibility interruption penalty — 1 eligible minute of restricted-app usage")
                put("points", -5)
            })
            put(JSONObject().apply {
                put("id", "ev_102")
                put("timestamp", "2026-12-04T10:02:00")
                put("event_type", "ACCESSIBILITY_INTERRUPTION_PENALTY")
                put("description", "Accessibility interruption penalty — 1 eligible minute of restricted-app usage")
                put("points", -5)
            })
            put(JSONObject().apply {
                put("id", "ev_103")
                put("timestamp", "2026-12-04T10:03:00")
                put("event_type", "ACCESSIBILITY_INTERRUPTION_PENALTY")
                put("description", "Accessibility interruption penalty — 1 eligible minute of restricted-app usage")
                put("points", -5)
            })
            put(JSONObject().apply {
                put("id", "ev_104")
                put("timestamp", "2026-12-04T11:00:00")
                put("event_type", "HOURLY_CHECKIN")
                put("description", "11:00 AM Study Block")
                put("points", 15)
                put("verification_status", "PENDING")
            })
        }
        val items = RewardsDashboardState.extractPointActivity(events, maxItems = 10)
        assertEquals(4, items.size)
        val groups = RewardsDashboardState.groupPointActivity(items)
        assertEquals(2, groups.size)

        val pendingGroup = groups.first { it.verificationStatus == "Pending" }
        assertEquals("+15 pts", pendingGroup.signedTotalPointsText)

        val accGroup = groups.first { it.title == "Accessibility monitoring interrupted" }
        assertEquals(3, accGroup.count)
        assertEquals("-15 pts", accGroup.signedTotalPointsText)
        assertEquals(listOf("ev_103", "ev_102", "ev_101"), accGroup.entries.map { it.recordId })

        val root = RewardsDashboardUi.createView(
            context,
            sampleSnapshot(pointActivity = items),
            RewardsDashboardUi.Callbacks(autoLiveRefresh = false)
        )
        val collapsedTexts = collectTexts(root)
        assertTrue(collapsedTexts.any { it == "Accessibility monitoring interrupted" })
        assertTrue(collapsedTexts.any { it == "3 records" })
        assertTrue(collapsedTexts.any { it == "Pending" })

        // Expanding reveals every individual transaction with its record ID and technical explanation
        val toggleBtn = root.findViewWithTag<View>("rewards_activity_group_toggle_1")
        assertNotNull(toggleBtn)
        toggleBtn!!.performClick()

        val expandedTexts = collectTexts(root)
        assertTrue(expandedTexts.any { it.contains("ev_101") })
        assertTrue(expandedTexts.any { it.contains("ev_102") })
        assertTrue(expandedTexts.any { it.contains("ev_103") })
        assertTrue(expandedTexts.any { it.contains("1 eligible minute of restricted-app usage") })
    }

    // ── 23. Gym Mode Three Sub-Sections & Expandable Permissions Technical Details ──

    @Test
    fun gymModeAndPermissions_showStructuredSubSectionsAndExpandableTechnicalDetails() {
        val timing = GymModeRules.calculateTiming("18:00", "2026-12-04", "Asia/Kolkata")
        val heartHistory = listOf(
            RewardsDashboardState.GymHeartHistoryItem(
                actionLabel = "Proof verified · Heart preserved",
                deltaLabel = "3/3 hearts",
                reason = "Gym workout proof verified",
                timestampLabel = "Dec 3 · 7:15 PM",
                isDeduction = false
            )
        )
        val gym = RewardsDashboardState.buildGymModeState(
            nowMs = timing.activationAvailableMs + 60_000L,
            timing = timing,
            isPlannedToday = true,
            planReason = "",
            activeSession = null,
            isMusicActive = false,
            isAlreadyUsedToday = false,
            heartsRemaining = 3,
            livesRemaining = 3,
            syncStatus = "SYNCED",
            nextResetLabel = "Mon, Dec 7",
            selectedActivityTitle = "Evening Strength Session",
            heartHistory = heartHistory
        )
        val deniedGrace = AccessibilityGraceManager.AccessibilityStatus(
            statusText = "Accessibility interrupted",
            isInterrupted = true,
            interruptedAtWallMs = 1_700_000_000_000L,
            graceDeadlineWallMs = 1_700_000_300_000L,
            remainingGraceMs = 120_000L,
            confirmedUsageDurationMs = 60_000L,
            recordedPenaltyPoints = 5,
            canOpenAccessibilitySettings = true
        )
        val perms = RewardsDashboardState.buildPermissionsEnforcementState(
            hasUsageAccess = true,
            monitoringSummary = "Monitoring 3 apps",
            accessibilityEnabled = false,
            accessibilityConnected = false,
            graceStatus = deniedGrace
        )

        val root = RewardsDashboardUi.createView(
            context,
            sampleSnapshot(gymMode = gym, permissions = perms),
            RewardsDashboardUi.Callbacks(autoLiveRefresh = false)
        )
        val initialTexts = collectTexts(root)
        assertTrue(initialTexts.any { it == "1. Gym status" })
        assertTrue(initialTexts.any { it == "2. Today's gym record" })
        assertTrue(initialTexts.any { it == "3. Accountability" })
        assertTrue(initialTexts.any { it == "Evening Strength Session" })

        // Technical enforcement timestamps hidden until expanded
        assertNull(root.findViewWithTag<View>("rewards_permissions_tech_body"))
        root.findViewWithTag<View>("rewards_permissions_tech_toggle")!!.performClick()
        val techBody = root.findViewWithTag<TextView>("rewards_permissions_tech_body")
        assertNotNull(techBody)
        assertTrue(techBody!!.text.toString().contains("Penalties: 5 pt(s)"))

        // Gym heart history toggle expands real heart history
        root.findViewWithTag<View>("rewards_gym_heart_history_toggle")!!.performClick()
        val afterHeartExpand = collectTexts(root)
        assertTrue(afterHeartExpand.any { it.contains("Proof verified · Heart preserved") })
    }

    // ── Helpers ───────────────────────────────────────────────────────────

    private fun sampleOverviewJson(availablePoints: Int, spent: Int): JSONObject {
        val wallet = CoinsMarketplaceManager.CoinWallet.calculate(availablePoints, 150, spent)
        return JSONObject().apply {
            put("success", true)
            put("wallet", JSONObject().apply {
                put("current_eligible_points_balance", wallet.currentEligiblePointsBalance)
                put("conversion_threshold_points", wallet.conversionThresholdPoints)
                put("lifetime_coins_spent", wallet.lifetimeCoinsSpent)
                put("available_coins", wallet.availableCoins)
                put("coin_debt", wallet.coinDebt)
            })
            put("products", JSONArray().apply {
                put(JSONObject().put("product_id", "mkt_youtube_15m").put("name", "YouTube").put("duration_minutes", 15).put("price_coins", 1))
                put(JSONObject().put("product_id", "mkt_instagram_15m").put("name", "Instagram").put("duration_minutes", 15).put("price_coins", 2))
                put(JSONObject().put("product_id", "mkt_social_combo_15m").put("name", "Social Combo").put("duration_minutes", 15).put("price_coins", 3))
            })
            put("purchases", JSONArray())
            put("ledger", JSONArray())
        }
    }

    private fun sampleYouTubePolicy(
        currentScore: Int,
        requiredScore: Int,
        canClaimPoints: Boolean,
        canClaimScheduled: Boolean,
        tamperingLocked: Boolean,
        reason: String = ""
    ): YouTubeRewardManager.AuthoritativeYouTubePolicy {
        return YouTubeRewardManager.AuthoritativeYouTubePolicy(
            success = true,
            decision = if (canClaimPoints || canClaimScheduled) "ALLOW" else "BLOCK",
            allowed = canClaimPoints || canClaimScheduled,
            reason = reason,
            scheduledAccess = YouTubeRewardManager.ScheduledAccessInfo(
                anchorDate = "2026-12-02",
                nextEligibleDate = "2026-12-04",
                unlockTime = "9:30 PM IST",
                isScheduledDay = canClaimScheduled,
                isUnlockedNow = canClaimScheduled,
                canClaimScheduled = canClaimScheduled,
                claimedToday = false,
                lastClaimedDate = "2026-12-02",
                secondsUntilNextUnlock = if (canClaimScheduled) 0 else 3600
            ),
            pointsAccess = YouTubeRewardManager.PointsAccessInfo(
                currentScore = currentScore,
                requiredScore = requiredScore,
                remainingPointsNeeded = (requiredScore - currentScore).coerceAtLeast(0),
                scoreEligible = currentScore >= requiredScore,
                canClaimPoints = canClaimPoints
            ),
            tamperingPenalties = YouTubeRewardManager.TamperingPenaltiesInfo(
                effectiveLockActive = tamperingLocked,
                effectiveLockReason = if (tamperingLocked) "Extension disabled" else "",
                effectiveLockRemainingSeconds = if (tamperingLocked) 72 * 3600 else 0,
                extensionLockActive = tamperingLocked,
                uncleanExitLockActive = false,
                recoverySunday = "Sunday"
            ),
            extensionIntegrity = YouTubeRewardManager.ExtensionIntegrityInfo(
                status = "VERIFIED",
                browser = "Chrome",
                connected = true
            ),
            activeEntitlement = null
        )
    }

    private fun sampleSnapshot(
        coinsHero: RewardsDashboardState.CoinsHeroState? = null,
        products: List<RewardsDashboardState.MarketplaceProductItem>? = null,
        rewardEligibility: RewardsDashboardState.RewardEligibilityState? = null,
        gymMode: RewardsDashboardState.GymModeSummaryState? = null,
        pointActivity: List<RewardsDashboardState.PointActivityItem> = emptyList(),
        permissions: RewardsDashboardState.PermissionsEnforcementState? = null
    ): RewardsDashboardUi.Snapshot {
        val wallet = CoinsMarketplaceManager.CoinWallet.calculate(320, 150, 0)
        val ov = sampleOverviewJson(320, 0)
        val timing = GymModeRules.calculateTiming("18:00", "2026-12-04", "Asia/Kolkata")
        val hero = coinsHero ?: RewardsDashboardState.buildCoinsHeroState(wallet, RewardsDashboardState.MarketplaceSyncState.SYNCED, 1)
        val prods = products ?: RewardsDashboardState.extractMarketplaceProducts(ov, wallet, false)
        val elig = rewardEligibility ?: RewardsDashboardState.buildRewardEligibilityState(
            policy = sampleYouTubePolicy(70, 80, canClaimPoints = false, canClaimScheduled = false, tamperingLocked = false),
            policyState = YouTubeRewardManager.PolicySyncState.POLICY_VERIFIED,
            isYouTubeActive = false,
            activeRemainingSeconds = 0,
            fallbackVerifiedScore = 70
        )
        val gym = gymMode ?: RewardsDashboardState.buildGymModeState(
            nowMs = timing.activationAvailableMs + 60_000L,
            timing = timing,
            isPlannedToday = true,
            planReason = "",
            activeSession = null,
            isMusicActive = false,
            isAlreadyUsedToday = false,
            heartsRemaining = 3,
            livesRemaining = 3,
            syncStatus = "SYNCED",
            nextResetLabel = "Mon, Dec 7"
        )
        val perms = permissions ?: RewardsDashboardState.buildPermissionsEnforcementState(
            hasUsageAccess = true,
            monitoringSummary = "Monitoring 2 apps",
            accessibilityEnabled = true,
            accessibilityConnected = true,
            graceStatus = AccessibilityGraceManager.AccessibilityStatus(
                statusText = "Accessibility enforcement active",
                isInterrupted = false,
                interruptedAtWallMs = 0L,
                graceDeadlineWallMs = 0L,
                remainingGraceMs = 0L,
                confirmedUsageDurationMs = 0L,
                recordedPenaltyPoints = 0,
                canOpenAccessibilitySettings = false
            )
        )
        val path = RewardsDashboardState.buildRewardPathState(
            verifiedScore = 70,
            currentStreakDays = 10,
            privileges = listOf(
                RewardsDashboardState.PrivilegeUnlockEntry("Spotify", 60, true, ""),
                RewardsDashboardState.PrivilegeUnlockEntry("YouTube", 80, false, "Score below 80")
            )
        )
        return RewardsDashboardUi.Snapshot(
            statusLabel = "StrictRecords Active",
            displayDate = "Fri, Dec 4",
            verifiedScore = 70,
            currentStreakDays = 10,
            coinsHero = hero,
            products = prods,
            purchases = emptyList(),
            coinHistory = emptyList(),
            rewardEligibility = elig,
            gymMode = gym,
            gymTiming = timing,
            activeGymSession = null,
            todayGymActivityId = "gym_2026-12-04",
            targetGymActivity = null,
            streakMilestones = RewardsDashboardState.buildStreakMilestones(10),
            pointActivity = pointActivity,
            permissions = perms,
            rewardPath = path,
            todayIsoDate = "2026-12-04",
            youtubePolicy = null,
            youtubePolicyState = YouTubeRewardManager.PolicySyncState.POLICY_VERIFIED
        )
    }

    private fun containsScrollView(view: View): Boolean {
        if (view is ScrollView) return true
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                if (containsScrollView(view.getChildAt(i))) return true
            }
        }
        return false
    }

    private fun collectTexts(view: View): List<String> = collectTextViews(view).map { it.text.toString() }

    private fun collectTextViews(view: View): List<TextView> {
        val out = mutableListOf<TextView>()
        if (view is TextView) out.add(view)
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                out.addAll(collectTextViews(view.getChildAt(i)))
            }
        }
        return out
    }
}
