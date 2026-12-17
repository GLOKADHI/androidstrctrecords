@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import org.json.JSONArray
import org.json.JSONObject
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Pure state models and deterministic evaluators for the StrictRecords
 * Rewards Dashboard & Coins Marketplace screen.
 *
 * Strictly preserves all backend formulas, keeps Points and Coins separate, converts
 * dense technical labels into readable titles without discarding audit data, and never
 * fabricates balances, product prices, eligibility states, or streak rewards.
 */
object RewardsDashboardState {

    enum class StatusTone { SUCCESS, GOLD, WARNING, ERROR, NEUTRAL }

    enum class MarketplaceSyncState(val label: String, val tone: StatusTone) {
        SYNCED("Synced", StatusTone.SUCCESS),
        SYNCING("Syncing", StatusTone.GOLD),
        OFFLINE("Offline", StatusTone.WARNING),
        SYNC_PENDING("Sync pending", StatusTone.WARNING)
    }

    data class CoinsHeroState(
        val availableCoins: Int,
        val eligiblePointsBalance: Int,
        val conversionThresholdPoints: Int,
        val pointsToNextCoin: Int,
        val eligibleCoinEntitlement: Int,
        val lifetimeCoinsSpent: Int,
        val coinDebt: Int,
        val conversionRuleText: String,
        val debtNotice: String?,
        val syncState: MarketplaceSyncState,
        val historyCount: Int
    ) {
        val hasCoinDebt: Boolean get() = coinDebt > 0
    }

    enum class ProductKind { YOUTUBE, INSTAGRAM, SOCIAL_COMBO, GYM_HEART, GENERIC }

    data class MarketplaceProductItem(
        val productId: String,
        val name: String,
        val durationLabel: String,
        val durationMinutes: Int,
        val priceCoins: Int,
        val kind: ProductKind,
        val canPurchase: Boolean,
        val unavailableReason: String?,
        val activationMode: String = CoinsMarketplaceManager.ACTIVATION_MODE_FIRST_USE,
        val quantityGranted: Int = 1
    )

    data class PurchasedPackageItem(
        val purchaseId: String,
        val productName: String,
        val status: String,
        val remainingSeconds: Int,
        val consumedSeconds: Int,
        val activationDeadline: String,
        val canRefund: Boolean,
        val productId: String = "",
        val activationMode: String = CoinsMarketplaceManager.ACTIVATION_MODE_FIRST_USE,
        val priceCoinsPaid: Int = 0,
        val txId: String = ""
    )

    data class GymHeartInventoryState(
        val weeklyIncludedHearts: Int = 3,
        val usedWeeklyHearts: Int = 0,
        val remainingWeeklyHearts: Int = 3,
        val lifetimePurchasedHearts: Int = 0,
        val lifetimePurchasedHeartsConsumed: Int = 0,
        val availablePurchasedHearts: Int = 0,
        val totalAvailableHearts: Int = 3,
        val lastResetWeekKey: String = ""
    ) {
        companion object {
            fun fromInventory(inv: CoinsMarketplaceManager.GymHeartInventory): GymHeartInventoryState =
                GymHeartInventoryState(
                    weeklyIncludedHearts = inv.weeklyIncludedHearts,
                    usedWeeklyHearts = inv.usedWeeklyHearts,
                    remainingWeeklyHearts = inv.remainingWeeklyHearts,
                    lifetimePurchasedHearts = inv.lifetimePurchasedHearts,
                    lifetimePurchasedHeartsConsumed = inv.lifetimePurchasedHeartsConsumed,
                    availablePurchasedHearts = inv.availablePurchasedHearts,
                    totalAvailableHearts = inv.totalAvailableHearts,
                    lastResetWeekKey = inv.lastResetWeekKey
                )

            fun fromSnapshot(snap: StrictRecordsLocalDb.GymHeartInventorySnapshot): GymHeartInventoryState =
                GymHeartInventoryState(
                    weeklyIncludedHearts = snap.weeklyIncludedHearts,
                    usedWeeklyHearts = snap.usedWeeklyHearts,
                    remainingWeeklyHearts = snap.remainingWeeklyHearts,
                    lifetimePurchasedHearts = snap.lifetimePurchasedHearts,
                    lifetimePurchasedHeartsConsumed = snap.lifetimePurchasedHeartsConsumed,
                    availablePurchasedHearts = snap.availablePurchasedHearts,
                    totalAvailableHearts = snap.totalAvailableHearts,
                    lastResetWeekKey = snap.lastResetWeekKey
                )
        }
    }

    data class GymHeartReceiptItem(
        val purchaseId: String,
        val txId: String,
        val idempotencyKey: String,
        val productName: String,
        val coinsSpent: Int,
        val heartsReceived: Int,
        val purchasedAtLabel: String,
        val status: String,
        val balanceAfter: GymHeartInventoryState? = null
    )

    data class CoinTransactionItem(
        val title: String,
        val amountLabel: String,
        val timestampLabel: String,
        val isPositive: Boolean,
        val detail: String
    )

    data class RewardEligibilityState(
        val statusBadge: String,
        val statusTone: StatusTone,
        val headline: String,
        val conciseSummary: String,
        val pointsRequirementText: String,
        val scheduleText: String,
        val nextClaimText: String?,
        val isActiveNow: Boolean,
        val activeRemainingSeconds: Int,
        val activeSourceLabel: String?,
        val canClaimScheduled: Boolean,
        val canClaimPoints: Boolean,
        val hasTamperingLock: Boolean,
        val tamperingSummary: String?,
        val policyDetailsText: String,
        val isOfflineOrStale: Boolean,
        val currentPointsText: String = "",
        val requiredPointsText: String = ""
    )

    enum class GymModePhase {
        ACTIVE,
        READY,
        WAITING_WINDOW,
        NOT_PLANNED,
        USED_TODAY,
        EXPIRED,
        NO_HEARTS
    }

    data class GymHeartHistoryItem(
        val actionLabel: String,
        val deltaLabel: String,
        val reason: String,
        val timestampLabel: String,
        val isDeduction: Boolean,
        val heartSource: String = "",
        val purchaseId: String = "",
        val txId: String = "",
        val currentInventoryLabel: String = ""
    )

    data class GymModeSummaryState(
        val phase: GymModePhase,
        val statusBadge: String,
        val statusTone: StatusTone,
        val scheduledTimeText: String,
        val activationWindowText: String,
        val completionStatusText: String,
        val heartsRemaining: Int,
        val maxHearts: Int,
        val livesRemaining: Int,
        val heartsSummaryText: String,
        val syncLabel: String?,
        val syncTone: StatusTone,
        val canActivateNow: Boolean,
        val isActiveNow: Boolean,
        val activeRemainingMs: Long,
        val policyDetailsText: String,
        val selectedActivityText: String = "No gym activity scheduled",
        val verificationStatusText: String = "Not started",
        val heartHistory: List<GymHeartHistoryItem> = emptyList(),
        val weeklyFreeHearts: Int = heartsRemaining.coerceIn(0, ThreeHeartAccountabilityEngine.MAX_HEARTS),
        val weeklyMaxHearts: Int = ThreeHeartAccountabilityEngine.MAX_HEARTS,
        val availablePurchasedHearts: Int = (heartsRemaining - ThreeHeartAccountabilityEngine.MAX_HEARTS).coerceAtLeast(0),
        val totalAvailableHearts: Int = heartsRemaining.coerceAtLeast(0),
        val receipts: List<GymHeartReceiptItem> = emptyList()
    )

    // ── Today's Point Activity Evaluator & Humanizer ──────────────────────

    data class PointActivityItem(
        val title: String,
        val description: String,
        val points: Int,
        val signedPointsText: String,
        val timestampLabel: String,
        val verificationStatus: String,
        val isPositive: Boolean,
        val rawEvent: JSONObject,
        val recordId: String = "",
        val rawEventType: String = "",
        val technicalExplanation: String = ""
    )

    /**
     * Visual grouping for repetitive point-activity records.
     * Preserves every individual [PointActivityItem] in [entries] so no transaction is ever lost.
     */
    data class PointActivityGroupItem(
        val groupKey: String,
        val title: String,
        val totalPoints: Int,
        val signedTotalPointsText: String,
        val isPositive: Boolean,
        val verificationStatus: String,
        val timeRangeLabel: String,
        val summaryExplanation: String,
        val entries: List<PointActivityItem>
    ) {
        val count: Int get() = entries.size
        val isGrouped: Boolean get() = entries.size > 1
    }

    data class PermissionsEnforcementState(
        val overallBadge: String,
        val overallTone: StatusTone,
        val appMonitoringEnabled: Boolean,
        val appMonitoringSummary: String,
        val enforcementEnabled: Boolean,
        val enforcementSummary: String,
        val lastVerificationOrInterruptionText: String,
        val isInterrupted: Boolean,
        val primaryEnforcementActionLabel: String,
        val opensUsageAccessSettings: Boolean,
        val appMonitoringStatusBadge: String = if (appMonitoringEnabled) "Granted" else "Required",
        val appMonitoringStatusTone: StatusTone = if (appMonitoringEnabled) StatusTone.SUCCESS else StatusTone.WARNING,
        val enforcementStatusBadge: String = when {
            isInterrupted -> "Interrupted"
            enforcementEnabled -> "Active"
            else -> "Disabled"
        },
        val enforcementStatusTone: StatusTone = when {
            isInterrupted -> StatusTone.WARNING
            enforcementEnabled -> StatusTone.SUCCESS
            else -> StatusTone.ERROR
        },
        val enforcementShortExplanation: String = enforcementSummary,
        val technicalDetailsText: String = lastVerificationOrInterruptionText
    )

    data class PrivilegeUnlockEntry(
        val appName: String,
        val requiredScore: Int,
        val unlocked: Boolean,
        val reason: String
    )

    data class RewardPathState(
        val nextUnlockTitle: String,
        val nextUnlockSubtitle: String,
        val currentProgress: Int,
        val requiredTarget: Int,
        val remainingAmount: Int,
        val unitLabel: String,
        val progressRatio: Float,
        val allUnlocked: Boolean,
        val privileges: List<PrivilegeUnlockEntry>
    )

    // ── Sync & Wallet Evaluators ──────────────────────────────────────────

    fun resolveMarketplaceSyncState(
        isFetching: Boolean,
        overview: JSONObject?,
        lastFetchSucceeded: Boolean?,
        hasPendingLocalChanges: Boolean = false
    ): MarketplaceSyncState {
        if (isFetching) return MarketplaceSyncState.SYNCING
        if (hasPendingLocalChanges) return MarketplaceSyncState.SYNC_PENDING
        val jsonSuccess = overview?.optBoolean("success", false) == true
        val hasProducts = (overview?.optJSONArray("products")?.length() ?: 0) > 0
        return when {
            lastFetchSucceeded == true && jsonSuccess -> MarketplaceSyncState.SYNCED
            lastFetchSucceeded == false -> MarketplaceSyncState.OFFLINE
            jsonSuccess || hasProducts -> MarketplaceSyncState.SYNCED
            else -> MarketplaceSyncState.OFFLINE
        }
    }

    fun buildCoinsHeroState(
        wallet: CoinsMarketplaceManager.CoinWallet,
        syncState: MarketplaceSyncState,
        historyCount: Int
    ): CoinsHeroState {
        val threshold = wallet.conversionThresholdPoints.coerceAtLeast(1)
        val ruleText = "$threshold eligible points = 1 Coin"
        val debtNotice = if (wallet.coinDebt > 0) {
            val plural = if (wallet.coinDebt == 1) "Coin" else "Coins"
            "Coin debt: ${wallet.coinDebt} $plural. Marketplace purchases are paused until eligible points cover the balance."
        } else {
            null
        }
        return CoinsHeroState(
            availableCoins = wallet.availableCoins.coerceAtLeast(0),
            eligiblePointsBalance = wallet.currentEligiblePointsBalance.coerceAtLeast(0),
            conversionThresholdPoints = threshold,
            pointsToNextCoin = wallet.pointsToNextCoin.coerceAtLeast(0),
            eligibleCoinEntitlement = wallet.eligibleCoinEntitlement.coerceAtLeast(0),
            lifetimeCoinsSpent = wallet.lifetimeCoinsSpent.coerceAtLeast(0),
            coinDebt = wallet.coinDebt.coerceAtLeast(0),
            conversionRuleText = ruleText,
            debtNotice = debtNotice,
            syncState = syncState,
            historyCount = historyCount.coerceAtLeast(0)
        )
    }

    // ── Marketplace Products & Purchases Evaluators ───────────────────────

    fun extractMarketplaceProducts(
        overview: JSONObject?,
        wallet: CoinsMarketplaceManager.CoinWallet,
        isOffline: Boolean = false
    ): List<MarketplaceProductItem> {
        val arr = overview?.optJSONArray("products") ?: return emptyList()
        val items = mutableListOf<MarketplaceProductItem>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val id = obj.optString("product_id", "").trim()
            val rawName = obj.optString("name", "").trim()
            if (id.isEmpty() && rawName.isEmpty()) continue
            val price = obj.optInt("price_coins", 0).coerceAtLeast(0)
            val kind = classifyProductKind(id, rawName)
            val actMode = obj.optString(
                "activation_mode",
                if (kind == ProductKind.GYM_HEART) {
                    CoinsMarketplaceManager.ACTIVATION_MODE_IMMEDIATE_INVENTORY
                } else {
                    CoinsMarketplaceManager.ACTIVATION_MODE_FIRST_USE
                }
            )
            val isImmediate = actMode.equals(CoinsMarketplaceManager.ACTIVATION_MODE_IMMEDIATE_INVENTORY, ignoreCase = true) ||
                kind == ProductKind.GYM_HEART
            val qtyGranted = obj.optInt("quantity_granted", 1).coerceAtLeast(1)
            val durationMin = if (isImmediate) 0 else obj.optInt("duration_minutes", 15).coerceAtLeast(1)
            val durationLabel = when (kind) {
                ProductKind.GYM_HEART -> "+$qtyGranted Purchased Heart"
                ProductKind.SOCIAL_COMBO -> "$durationMin min per app"
                else -> "$durationMin min"
            }
            val (canPurchase, reason) = when {
                isOffline -> false to "Reconnect to purchase"
                wallet.coinDebt > 0 -> false to "Clear ${wallet.coinDebt} Coin debt first"
                wallet.availableCoins < price -> {
                    val missing = price - wallet.availableCoins
                    val unit = if (missing == 1) "Coin" else "Coins"
                    false to "Need $missing more $unit"
                }
                else -> true to null
            }
            items.add(
                MarketplaceProductItem(
                    productId = id,
                    name = rawName.ifBlank { defaultNameForKind(kind) },
                    durationLabel = durationLabel,
                    durationMinutes = durationMin,
                    priceCoins = price,
                    kind = kind,
                    canPurchase = canPurchase,
                    unavailableReason = reason,
                    activationMode = actMode,
                    quantityGranted = qtyGranted
                )
            )
        }
        return items
    }

    private fun classifyProductKind(productId: String, name: String): ProductKind {
        val key = (productId + " " + name).lowercase(Locale.US)
        return when {
            key.contains("gym_heart") || key.contains("mkt_gym_heart") || key.contains("gym-mode-heart") || key.contains("gym mode heart") -> ProductKind.GYM_HEART
            key.contains("combo") || (key.contains("youtube") && key.contains("instagram")) -> ProductKind.SOCIAL_COMBO
            key.contains("youtube") -> ProductKind.YOUTUBE
            key.contains("instagram") -> ProductKind.INSTAGRAM
            else -> ProductKind.GENERIC
        }
    }

    private fun defaultNameForKind(kind: ProductKind): String = when (kind) {
        ProductKind.YOUTUBE -> "YouTube"
        ProductKind.INSTAGRAM -> "Instagram"
        ProductKind.SOCIAL_COMBO -> "Social Combo"
        ProductKind.GYM_HEART -> "Gym Mode Heart (+1)"
        ProductKind.GENERIC -> "App Pass"
    }

    fun extractGymHeartInventory(overview: JSONObject?): GymHeartInventoryState {
        val obj = overview?.optJSONObject("gym_hearts") ?: return GymHeartInventoryState()
        return GymHeartInventoryState.fromInventory(CoinsMarketplaceManager.GymHeartInventory.fromJson(obj))
    }

    fun extractGymHeartReceipts(
        overview: JSONObject?,
        cachedReceipts: List<JSONObject> = emptyList()
    ): List<GymHeartReceiptItem> {
        val merged = LinkedHashMap<String, JSONObject>()
        cachedReceipts.forEach { r ->
            val pid = r.optString("purchase_id", "").trim()
            if (pid.isNotBlank()) merged[pid] = r
        }
        val purchases = overview?.optJSONArray("purchases")
        if (purchases != null) {
            for (i in 0 until purchases.length()) {
                val p = purchases.optJSONObject(i) ?: continue
                val pid = p.optString("purchase_id", "").trim()
                val prodId = p.optString("product_id", "")
                val actMode = p.optString("activation_mode", "")
                val isHeart = prodId == CoinsMarketplaceManager.PRODUCT_GYM_HEART_1 ||
                    actMode.equals(CoinsMarketplaceManager.ACTIVATION_MODE_IMMEDIATE_INVENTORY, ignoreCase = true)
                if (pid.isNotBlank() && isHeart && !merged.containsKey(pid)) {
                    merged[pid] = p
                }
            }
        }
        return merged.values.filter { obj ->
            obj.optString("product_id", "") == CoinsMarketplaceManager.PRODUCT_GYM_HEART_1 ||
                obj.optString("activation_mode", "").equals(CoinsMarketplaceManager.ACTIVATION_MODE_IMMEDIATE_INVENTORY, ignoreCase = true)
        }.map { obj ->
            val balObj = obj.optJSONObject("balance_after")
            val balAfter = balObj?.let {
                GymHeartInventoryState.fromInventory(CoinsMarketplaceManager.GymHeartInventory.fromJson(it))
            }
            val paid = kotlin.math.abs(obj.optInt("price_coins_paid", kotlin.math.abs(obj.optInt("coins", obj.optInt("coin_delta", 3)))))
            GymHeartReceiptItem(
                purchaseId = obj.optString("purchase_id", ""),
                txId = obj.optString("tx_id", ""),
                idempotencyKey = obj.optString("idempotency_key", ""),
                productName = obj.optString("product_name", "Gym Mode Heart (+1)").ifBlank { "Gym Mode Heart (+1)" },
                coinsSpent = paid,
                heartsReceived = obj.optInt("gym_hearts_granted", 1).coerceAtLeast(1),
                purchasedAtLabel = formatShortTimestamp(obj.optString("purchased_at", "")),
                status = obj.optString("status", "PURCHASED"),
                balanceAfter = balAfter
            )
        }
    }

    fun extractPurchasedPackages(overview: JSONObject?): List<PurchasedPackageItem> {
        val arr = overview?.optJSONArray("purchases") ?: return emptyList()
        val result = mutableListOf<PurchasedPackageItem>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val status = obj.optString("status", "UNKNOWN").uppercase(Locale.US)
            val consumed = obj.optInt("total_consumed_seconds", 0).coerceAtLeast(0)
            val remaining = obj.optInt("remaining_seconds", obj.optInt("total_remaining_seconds", 0)).coerceAtLeast(0)
            val purchaseId = obj.optString("purchase_id", "")
            val productId = obj.optString("product_id", "")
            val activationMode = obj.optString(
                "activation_mode",
                if (productId == CoinsMarketplaceManager.PRODUCT_GYM_HEART_1) {
                    CoinsMarketplaceManager.ACTIVATION_MODE_IMMEDIATE_INVENTORY
                } else {
                    CoinsMarketplaceManager.ACTIVATION_MODE_FIRST_USE
                }
            )
            val isImmediate = activationMode.equals(CoinsMarketplaceManager.ACTIVATION_MODE_IMMEDIATE_INVENTORY, ignoreCase = true) ||
                productId == CoinsMarketplaceManager.PRODUCT_GYM_HEART_1
            val canRefund = !isImmediate &&
                status in setOf("PURCHASED_UNUSED", "ACTIVATION_PENDING") &&
                consumed == 0 &&
                purchaseId.isNotBlank()
            result.add(
                PurchasedPackageItem(
                    purchaseId = purchaseId,
                    productName = obj.optString("product_name", "Pass").ifBlank { "Pass" },
                    status = status,
                    remainingSeconds = remaining,
                    consumedSeconds = consumed,
                    activationDeadline = obj.optString("activation_deadline", obj.optString("activation_expires_at", "")),
                    canRefund = canRefund,
                    productId = productId,
                    activationMode = activationMode,
                    priceCoinsPaid = obj.optInt("price_coins_paid", 0).coerceAtLeast(0),
                    txId = obj.optString("tx_id", "")
                )
            )
        }
        return result
    }

    fun extractCoinHistory(overview: JSONObject?): List<CoinTransactionItem> {
        val arr = overview?.optJSONArray("ledger")
            ?: overview?.optJSONArray("history")
            ?: overview?.optJSONArray("transactions")
            ?: return emptyList()
        val out = mutableListOf<CoinTransactionItem>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val delta = obj.optInt("coins_delta", obj.optInt("coins", obj.optInt("amount", 0)))
            val rawType = obj.optString("tx_type", "").ifBlank {
                obj.optString("event_type", obj.optString("type", "Coin event"))
            }
            val eventType = rawType
                .replace("_", " ")
                .lowercase(Locale.US)
                .replaceFirstChar { it.uppercase(Locale.US) }
            val detail = obj.optString("description", obj.optString("product_name", "")).trim()
            val ts = formatShortTimestamp(obj.optString("created_at", obj.optString("timestamp", "")))
            val sign = if (delta > 0) "+" else ""
            out.add(
                CoinTransactionItem(
                    title = eventType.ifBlank { "Coin activity" },
                    amountLabel = "$sign$delta ${if (kotlin.math.abs(delta) == 1) "Coin" else "Coins"}",
                    timestampLabel = ts,
                    isPositive = delta >= 0,
                    detail = detail
                )
            )
        }
        return out
    }

    // ── Reward Eligibility (YouTube Reward) Evaluator ─────────────────────

    fun buildRewardEligibilityState(
        policy: YouTubeRewardManager.AuthoritativeYouTubePolicy?,
        policyState: YouTubeRewardManager.PolicySyncState,
        isYouTubeActive: Boolean,
        activeRemainingSeconds: Int,
        fallbackVerifiedScore: Int,
        fallbackRequiredScore: Int = 80
    ): RewardEligibilityState {
        val safeRem = activeRemainingSeconds.coerceAtLeast(0)
        val detailsLines = mutableListOf<String>()
        detailsLines.add(YouTubeRewardManager.ANDROID_PLATFORM_DISCLOSURE)

        if (policy != null) {
            val ext = policy.extensionIntegrity
            val extLabel = if (ext.connected) "Connected (${ext.browser.ifBlank { "Browser" }})" else ext.status.ifBlank { "Not verified" }
            detailsLines.add("Browser extension integrity: $extLabel.")
            if (policy.tamperingPenalties.recoverySunday.isNotBlank()) {
                detailsLines.add("Penalty recovery window: ${policy.tamperingPenalties.recoverySunday}.")
            }
        }

        if (isYouTubeActive && safeRem > 0) {
            val src = when (policy?.activeEntitlement?.rewardSource?.uppercase(Locale.US)) {
                "SCHEDULED" -> "Scheduled alternate-day reward"
                "POINTS" -> "Verified points reward"
                else -> "Active YouTube entitlement"
            }
            val ptsInfo = policy?.pointsAccess
            val reqScore = ptsInfo?.requiredScore ?: fallbackRequiredScore
            val curScore = ptsInfo?.currentScore ?: fallbackVerifiedScore
            val schedText = buildScheduleSummary(policy?.scheduledAccess)
            return RewardEligibilityState(
                statusBadge = "ACTIVE · ${formatMinutesSeconds(safeRem)}",
                statusTone = StatusTone.SUCCESS,
                headline = "YouTube reward is active",
                conciseSummary = "Access is open for ${formatMinutesSeconds(safeRem)} with Picture-in-Picture allowed.",
                pointsRequirementText = "$curScore / $reqScore pts",
                scheduleText = schedText,
                nextClaimText = "Reward session currently running",
                isActiveNow = true,
                activeRemainingSeconds = safeRem,
                activeSourceLabel = src,
                canClaimScheduled = false,
                canClaimPoints = false,
                hasTamperingLock = false,
                tamperingSummary = null,
                policyDetailsText = detailsLines.joinToString("\n\n"),
                isOfflineOrStale = false,
                currentPointsText = "$curScore verified pts",
                requiredPointsText = "$reqScore pts required"
            )
        }

        if (policy == null) {
            val isSyncing = policyState == YouTubeRewardManager.PolicySyncState.POLICY_SYNCING
            val badge = if (isSyncing) "SYNCING" else "OFFLINE"
            val summary = if (isSyncing) {
                "Checking authoritative YouTube reward eligibility with the server."
            } else {
                "Authoritative reward policy is currently offline. Claims require a verified server connection."
            }
            return RewardEligibilityState(
                statusBadge = badge,
                statusTone = if (isSyncing) StatusTone.GOLD else StatusTone.WARNING,
                headline = if (isSyncing) "Verifying reward eligibility" else "Reward policy offline",
                conciseSummary = summary,
                pointsRequirementText = "$fallbackVerifiedScore / $fallbackRequiredScore pts",
                scheduleText = "Alternate days · 9:30 PM IST",
                nextClaimText = "Reconnect to check next eligible claim time",
                isActiveNow = false,
                activeRemainingSeconds = 0,
                activeSourceLabel = null,
                canClaimScheduled = false,
                canClaimPoints = false,
                hasTamperingLock = false,
                tamperingSummary = null,
                policyDetailsText = detailsLines.joinToString("\n\n"),
                isOfflineOrStale = !isSyncing,
                currentPointsText = "$fallbackVerifiedScore verified pts",
                requiredPointsText = "$fallbackRequiredScore pts required"
            )
        }

        val pts = policy.pointsAccess
        val sched = policy.scheduledAccess
        val pen = policy.tamperingPenalties
        val isVerified = policyState == YouTubeRewardManager.PolicySyncState.POLICY_VERIFIED
        val isStale = policyState == YouTubeRewardManager.PolicySyncState.POLICY_STALE ||
            policyState == YouTubeRewardManager.PolicySyncState.POLICY_UNAVAILABLE

        val canClaimSched = isVerified && !pen.effectiveLockActive && sched.canClaimScheduled
        val canClaimPts = isVerified && !pen.effectiveLockActive && pts.canClaimPoints

        val nextClaim = when {
            canClaimSched -> "Open now (${sched.unlockTime.ifBlank { "9:30 PM IST" }})"
            sched.claimedToday -> "${sched.nextEligibleDate.ifBlank { "Next alternate day" }} at ${sched.unlockTime.ifBlank { "9:30 PM IST" }}"
            sched.nextEligibleDate.isNotBlank() -> "${sched.nextEligibleDate} at ${sched.unlockTime.ifBlank { "9:30 PM IST" }}"
            else -> "Alternate days at ${sched.unlockTime.ifBlank { "9:30 PM IST" }}"
        }

        val (badge, tone, headline, summary, tamperMsg) = when {
            pen.effectiveLockActive -> {
                val hrs = (pen.effectiveLockRemainingSeconds / 3600).coerceAtLeast(1)
                val reason = pen.effectiveLockReason.ifBlank { "Integrity penalty lock active" }
                Quintet(
                    "LOCKED · ${hrs}h",
                    StatusTone.ERROR,
                    "YouTube reward temporarily locked",
                    "$reason (${hrs}h remaining).",
                    "$reason · ${hrs}h remaining"
                )
            }
            canClaimSched || canClaimPts -> {
                val via = when {
                    canClaimSched && canClaimPts -> "Eligible via both verified points and today's scheduled slot."
                    canClaimSched -> "Eligible via alternate-day schedule (20 min)."
                    else -> "Eligible via verified discipline score (${pts.currentScore}/${pts.requiredScore} pts)."
                }
                Quintet(
                    "ELIGIBLE",
                    StatusTone.SUCCESS,
                    "20-minute YouTube reward ready",
                    via,
                    null
                )
            }
            isStale -> {
                Quintet(
                    "RECONNECT",
                    StatusTone.WARNING,
                    "Policy refresh required",
                    "Cached policy is stale. Tap Refresh when online to claim.",
                    null
                )
            }
            else -> {
                val needed = pts.remainingPointsNeeded.coerceAtLeast(0)
                val why = when {
                    policy.reason.isNotBlank() -> policy.reason
                    needed > 0 -> "Earn $needed more verified pts (${pts.currentScore}/${pts.requiredScore}) or wait for the next scheduled slot."
                    else -> "No claim window is currently open."
                }
                Quintet(
                    "NOT ELIGIBLE",
                    StatusTone.NEUTRAL,
                    "YouTube reward locked for now",
                    why,
                    null
                )
            }
        }

        return RewardEligibilityState(
            statusBadge = badge,
            statusTone = tone,
            headline = headline,
            conciseSummary = summary,
            pointsRequirementText = "${pts.currentScore} / ${pts.requiredScore} pts",
            scheduleText = buildScheduleSummary(sched),
            nextClaimText = nextClaim,
            isActiveNow = false,
            activeRemainingSeconds = 0,
            activeSourceLabel = null,
            canClaimScheduled = canClaimSched,
            canClaimPoints = canClaimPts,
            hasTamperingLock = pen.effectiveLockActive,
            tamperingSummary = tamperMsg,
            policyDetailsText = detailsLines.joinToString("\n\n"),
            isOfflineOrStale = isStale,
            currentPointsText = "${pts.currentScore} verified pts",
            requiredPointsText = "${pts.requiredScore} pts required"
        )
    }

    private data class Quintet<A, B, C, D, E>(val first: A, val second: B, val third: C, val fourth: D, val fifth: E)

    private fun buildScheduleSummary(sched: YouTubeRewardManager.ScheduledAccessInfo?): String {
        if (sched == null) return "Alternate days · 9:30 PM IST"
        val time = sched.unlockTime.ifBlank { "9:30 PM IST" }
        return when {
            sched.claimedToday -> "Claimed today · Next ${sched.nextEligibleDate.ifBlank { "in 2 days" }}"
            sched.isScheduledDay && sched.isUnlockedNow -> "Scheduled today · Open now ($time)"
            sched.isScheduledDay -> "Scheduled today · Opens at $time"
            sched.nextEligibleDate.isNotBlank() -> "Alternate days · Next ${sched.nextEligibleDate} ($time)"
            else -> "Alternate days · $time"
        }
    }

    // ── Gym Mode Evaluator ────────────────────────────────────────────────

    fun buildGymModeState(
        nowMs: Long,
        timing: GymModeRules.GymTiming,
        isPlannedToday: Boolean,
        planReason: String,
        activeSession: GymModeRules.GymModeSession?,
        isMusicActive: Boolean,
        isAlreadyUsedToday: Boolean,
        heartsRemaining: Int,
        livesRemaining: Int,
        syncStatus: String,
        nextResetLabel: String,
        selectedActivityTitle: String = "",
        heartHistory: List<GymHeartHistoryItem> = emptyList(),
        weeklyFreeHearts: Int? = null,
        availablePurchasedHearts: Int? = null,
        receipts: List<GymHeartReceiptItem> = emptyList()
    ): GymModeSummaryState {
        val resolvedWeekly = if (weeklyFreeHearts != null) {
            weeklyFreeHearts.coerceIn(0, ThreeHeartAccountabilityEngine.MAX_HEARTS)
        } else {
            heartsRemaining.coerceIn(0, ThreeHeartAccountabilityEngine.MAX_HEARTS)
        }
        val resolvedPurchased = if (availablePurchasedHearts != null) {
            availablePurchasedHearts.coerceAtLeast(0)
        } else if (weeklyFreeHearts != null) {
            0
        } else {
            (heartsRemaining - ThreeHeartAccountabilityEngine.MAX_HEARTS).coerceAtLeast(0)
        }
        val safeHearts = if (weeklyFreeHearts != null || availablePurchasedHearts != null) {
            resolvedWeekly + resolvedPurchased
        } else {
            heartsRemaining.coerceAtLeast(0)
        }
        val safeLives = livesRemaining.coerceAtLeast(0)

        val phase = when {
            isMusicActive && activeSession != null -> GymModePhase.ACTIVE
            !isPlannedToday -> GymModePhase.NOT_PLANNED
            safeLives <= 0 || safeHearts <= 0 -> GymModePhase.NO_HEARTS
            isAlreadyUsedToday -> GymModePhase.USED_TODAY
            nowMs < timing.activationAvailableMs -> GymModePhase.WAITING_WINDOW
            nowMs >= timing.scheduledExpiryMs -> GymModePhase.EXPIRED
            else -> GymModePhase.READY
        }

        val (badge, tone, completion) = when (phase) {
            GymModePhase.ACTIVE -> Triple("ACTIVE", StatusTone.SUCCESS, "Workout music active · Proof required before expiry")
            GymModePhase.READY -> Triple("READY", StatusTone.GOLD, "Activation window open · Ready to unlock Samsung Music & Spotify")
            GymModePhase.WAITING_WINDOW -> Triple("SCHEDULED", StatusTone.WARNING, "Scheduled for ${timing.scheduledTimeFormatted} · Opens at ${timing.activationAvailableFormatted}")
            GymModePhase.NOT_PLANNED -> Triple("UNSCHEDULED", StatusTone.NEUTRAL, planReason.ifBlank { "No gym session planned for today" })
            GymModePhase.USED_TODAY -> Triple("COMPLETED", StatusTone.SUCCESS, "Today's Gym Mode session has been used")
            GymModePhase.EXPIRED -> Triple("EXPIRED", StatusTone.NEUTRAL, "Today's activation window closed at ${timing.scheduledExpiryFormatted}")
            GymModePhase.NO_HEARTS -> Triple("LOCKED", StatusTone.ERROR, "0 hearts remaining · Resets $nextResetLabel")
        }

        val verificationStatus = when (phase) {
            GymModePhase.ACTIVE -> "Workout proof pending submission"
            GymModePhase.USED_TODAY -> "Session recorded · Submit or check proof status"
            GymModePhase.READY -> "Waiting for activation"
            GymModePhase.WAITING_WINDOW -> "Scheduled · Verification opens after activation"
            GymModePhase.NOT_PLANNED -> "No verification required today"
            GymModePhase.EXPIRED -> "Window closed without activation"
            GymModePhase.NO_HEARTS -> "Paused until weekly heart reset ($nextResetLabel)"
        }

        val resolvedActivity = when {
            selectedActivityTitle.isNotBlank() -> selectedActivityTitle
            isPlannedToday -> "Scheduled Gym Workout (${timing.scheduledTimeFormatted})"
            else -> "No gym activity selected for today"
        }

        val (syncLabel, syncTone) = when (syncStatus) {
            "PENDING_SYNC" -> "Local activation · Sync queued" to StatusTone.WARNING
            "CONFLICT" -> "Sync conflict · Review needed" to StatusTone.ERROR
            "SYNCED" -> "Synced with ledger" to StatusTone.SUCCESS
            else -> null to StatusTone.NEUTRAL
        }

        val activeRem = if (isMusicActive && activeSession != null) {
            (activeSession.accessExpiryMs - nowMs).coerceAtLeast(0L)
        } else {
            0L
        }

        val policyDetails = buildString {
            append("Permitted apps while active: Samsung Music & Spotify only. YouTube, Instagram, and web browsing remain locked.\n\n")
            append("Activation opens 5 minutes before scheduled start (${timing.activationAvailableFormatted}) and ends at ${timing.scheduledExpiryFormatted}.\n\n")
            append("Early exit revokes music immediately while keeping today's Gym proof obligation active. Weekly free hearts (3) are used first; purchased hearts persist across Monday 12:00 AM resets.")
        }

        val summaryText = if (resolvedPurchased > 0) {
            "$resolvedWeekly/${ThreeHeartAccountabilityEngine.MAX_HEARTS} weekly free + $resolvedPurchased purchased ($safeHearts total) · Resets $nextResetLabel"
        } else {
            "$safeHearts of ${ThreeHeartAccountabilityEngine.MAX_HEARTS} hearts remaining · Resets $nextResetLabel"
        }

        return GymModeSummaryState(
            phase = phase,
            statusBadge = badge,
            statusTone = tone,
            scheduledTimeText = if (isPlannedToday) timing.scheduledTimeFormatted else "Not scheduled",
            activationWindowText = if (isPlannedToday) {
                "${timing.activationAvailableFormatted} – ${timing.scheduledExpiryFormatted}"
            } else {
                "Update today's gym plan below"
            },
            completionStatusText = completion,
            heartsRemaining = safeHearts,
            maxHearts = ThreeHeartAccountabilityEngine.MAX_HEARTS,
            livesRemaining = safeLives,
            heartsSummaryText = summaryText,
            syncLabel = syncLabel,
            syncTone = syncTone,
            canActivateNow = phase == GymModePhase.READY,
            isActiveNow = phase == GymModePhase.ACTIVE,
            activeRemainingMs = activeRem,
            policyDetailsText = policyDetails,
            selectedActivityText = resolvedActivity,
            verificationStatusText = verificationStatus,
            heartHistory = heartHistory,
            weeklyFreeHearts = resolvedWeekly,
            weeklyMaxHearts = ThreeHeartAccountabilityEngine.MAX_HEARTS,
            availablePurchasedHearts = resolvedPurchased,
            totalAvailableHearts = safeHearts,
            receipts = receipts
        )
    }

    fun formatHeartHistory(entries: List<ThreeHeartAccountabilityEngine.HeartLedgerEntry>, maxItems: Int = 5): List<GymHeartHistoryItem> {
        if (entries.isEmpty()) return emptyList()
        val sdf = SimpleDateFormat("MMM d · h:mm a", Locale.US)
        return entries.take(maxItems.coerceAtLeast(1)).map { entry ->
            val actionLabel = when (entry.action.uppercase(Locale.US)) {
                "DEDUCTION" -> "Heart deducted"
                "PURCHASE_CREDIT" -> "Purchased heart added"
                "VERIFICATION_PRESERVED" -> "Proof verified · Heart preserved"
                "ADMIN_RESET", "WEEKLY_RESET" -> "Hearts restored"
                else -> entry.action.replace("_", " ").lowercase(Locale.US).replaceFirstChar { it.uppercase(Locale.US) }
            }
            val balLabel = if (entry.newHearts > ThreeHeartAccountabilityEngine.MAX_HEARTS) {
                "${entry.newHearts} total"
            } else {
                "${entry.newHearts}/3"
            }
            val deltaLabel = when {
                entry.heartsChanged < 0 -> "${entry.heartsChanged} heart ($balLabel)"
                entry.heartsChanged > 0 -> "+${entry.heartsChanged} ${if (entry.heartsChanged == 1) "heart" else "hearts"} ($balLabel)"
                else -> "$balLabel hearts"
            }
            val ts = if (entry.timestampMs > 0L) sdf.format(Date(entry.timestampMs)) else ""
            GymHeartHistoryItem(
                actionLabel = actionLabel,
                deltaLabel = deltaLabel,
                reason = entry.reason.ifBlank { entry.decision },
                timestampLabel = ts,
                isDeduction = entry.heartsChanged < 0
            )
        }
    }

    // ── Today's Point Activity Evaluator & Humanizer ──────────────────────

    /**
     * Converts dense technical backend descriptions into clear, human-readable titles
     * while preserving the exact technical detail separately for inspection.
     */
    fun humanizeActivityRecord(eventType: String, rawDescription: String): Pair<String, String> {
        val cleanDesc = rawDescription.trim()
        val combined = "$eventType $cleanDesc".lowercase(Locale.US)

        return when {
            combined.contains("accessibility interruption") ||
                combined.contains("accessibility_interruption") ||
                combined.contains("accessibility monitoring") ||
                eventType.equals("ACCESSIBILITY_INTERRUPTION_PENALTY", ignoreCase = true) -> {
                "Accessibility monitoring interrupted" to cleanDesc.ifBlank {
                    "Restricted-app usage detected while Accessibility monitoring was interrupted."
                }
            }
            combined.contains("restricted-app") ||
                combined.contains("restricted app") ||
                eventType.equals("RESTRICTED_APP_PENALTY", ignoreCase = true) -> {
                "Restricted app usage penalty" to cleanDesc
            }
            eventType.equals("HOURLY_CHECKIN", ignoreCase = true) -> {
                val title = if (cleanDesc.isNotBlank() && cleanDesc.length <= 54) cleanDesc else "Hourly check-in completed"
                title to if (cleanDesc == title) "" else cleanDesc
            }
            eventType.equals("MISSED_CHECKPOINT", ignoreCase = true) || combined.contains("missed hourly checkpoint") -> {
                "Missed hourly checkpoint" to if (cleanDesc.equals("Missed hourly checkpoint", ignoreCase = true)) "" else cleanDesc
            }
            eventType.equals("WAKEUP_VERIFIED", ignoreCase = true) -> {
                "Wake-up verification completed" to cleanDesc
            }
            eventType.equals("PROOF_APPROVED", ignoreCase = true) -> {
                "Proof approved" to cleanDesc
            }
            eventType.equals("PROOF_REJECTED", ignoreCase = true) -> {
                "Proof rejected" to cleanDesc
            }
            eventType.equals("GYM_SKIPPED", ignoreCase = true) -> {
                "Gym session missed" to cleanDesc
            }
            else -> {
                val fallbackTitle = LedgerSyncRules.transactionTitle(eventType)
                if (cleanDesc.isNotBlank() && cleanDesc.length <= 56 && !cleanDesc.contains("—")) {
                    cleanDesc to ""
                } else {
                    fallbackTitle to cleanDesc
                }
            }
        }
    }

    fun extractPointActivity(events: JSONArray?, maxItems: Int = 15): List<PointActivityItem> {
        if (events == null || events.length() == 0) return emptyList()
        val limit = maxItems.coerceAtLeast(1)
        val out = mutableListOf<PointActivityItem>()
        for (i in events.length() - 1 downTo 0) {
            if (out.size >= limit) break
            val ev = events.optJSONObject(i) ?: continue
            val eventType = ev.optString("event_type", "Score event")
            val points = ev.optInt("points", 0)
            val rawDesc = ev.optString("description", "").trim()
            val (friendlyTitle, technicalExplanation) = humanizeActivityRecord(eventType, rawDesc)
            val ts = formatShortTimestamp(ev.optString("timestamp", ""))
            val recordId = ev.optString("id", ev.optString("event_id", ev.optString("record_id", ""))).trim()
            val rawStatus = ev.optString("verification_status", ev.optString("status", "")).trim()
            val isPending = rawStatus.equals("PENDING", ignoreCase = true)
            val isProvisional = ev.optBoolean("is_provisional", false) ||
                rawStatus.equals("PROVISIONAL", ignoreCase = true)
            val verification = when {
                isPending -> "Pending"
                isProvisional -> "Provisional"
                points < 0 -> "Recorded"
                else -> "Verified"
            }
            val signed = formatSignedPoints(points)
            out.add(
                PointActivityItem(
                    title = friendlyTitle,
                    description = rawDesc.ifBlank { friendlyTitle },
                    points = points,
                    signedPointsText = signed,
                    timestampLabel = ts,
                    verificationStatus = verification,
                    isPositive = points >= 0,
                    rawEvent = ev,
                    recordId = recordId,
                    rawEventType = eventType,
                    technicalExplanation = technicalExplanation
                )
            )
        }
        return out
    }

    /**
     * Visually groups repetitive identical activity records (matching title, sign, and status)
     * while preserving every single individual transaction, timestamp, event ID, and penalty
     * inside [PointActivityGroupItem.entries].
     */
    fun groupPointActivity(items: List<PointActivityItem>): List<PointActivityGroupItem> {
        if (items.isEmpty()) return emptyList()
        val grouped = LinkedHashMap<String, MutableList<PointActivityItem>>()
        items.forEach { item ->
            val key = "${item.title.lowercase(Locale.US)}|${item.isPositive}|${item.verificationStatus.lowercase(Locale.US)}"
            grouped.getOrPut(key) { mutableListOf() }.add(item)
        }
        return grouped.entries.map { (key, list) ->
            val first = list.first()
            val totalPts = list.sumOf { it.points }
            val distinctTimestamps = list.map { it.timestampLabel }.filter { it.isNotBlank() }
            val timeRange = when {
                distinctTimestamps.isEmpty() -> ""
                distinctTimestamps.size == 1 -> distinctTimestamps.first()
                distinctTimestamps.first() == distinctTimestamps.last() -> distinctTimestamps.first()
                else -> "${distinctTimestamps.last()} – ${distinctTimestamps.first()}"
            }
            val summaryExplanation = if (list.size > 1) {
                val perRecord = list.map { it.signedPointsText }.distinct()
                if (perRecord.size == 1) {
                    "${list.size} separate entries (${perRecord.first()} each). Expand to inspect every record."
                } else {
                    "${list.size} separate entries totaling ${formatSignedPoints(totalPts)}. Expand to inspect every record."
                }
            } else {
                first.technicalExplanation
            }
            PointActivityGroupItem(
                groupKey = key,
                title = first.title,
                totalPoints = totalPts,
                signedTotalPointsText = formatSignedPoints(totalPts),
                isPositive = totalPts >= 0,
                verificationStatus = first.verificationStatus,
                timeRangeLabel = timeRange,
                summaryExplanation = summaryExplanation,
                entries = list.toList()
            )
        }
    }

    // ── Permissions & Enforcement Evaluator ───────────────────────────────

    fun buildPermissionsEnforcementState(
        hasUsageAccess: Boolean,
        monitoringSummary: String,
        accessibilityEnabled: Boolean,
        accessibilityConnected: Boolean,
        graceStatus: AccessibilityGraceManager.AccessibilityStatus
    ): PermissionsEnforcementState {
        val enforcementHealthy = accessibilityEnabled && accessibilityConnected && !graceStatus.isInterrupted
        val allGranted = hasUsageAccess && enforcementHealthy

        val (overallBadge, overallTone) = when {
            graceStatus.isInterrupted -> "INTERRUPTED" to StatusTone.WARNING
            allGranted -> "ACTIVE" to StatusTone.SUCCESS
            enforcementHealthy || hasUsageAccess -> "PARTIAL" to StatusTone.WARNING
            else -> "ACTION NEEDED" to StatusTone.ERROR
        }

        val lastVerificationOrInterruption = if (graceStatus.isInterrupted && graceStatus.interruptedAtWallMs > 0L) {
            val sdf = SimpleDateFormat("h:mm a", Locale.US)
            val interruptedAt = sdf.format(Date(graceStatus.interruptedAtWallMs))
            val deadline = if (graceStatus.graceDeadlineWallMs > 0L) sdf.format(Date(graceStatus.graceDeadlineWallMs)) else "--:--"
            "Interrupted $interruptedAt · Grace until $deadline · Penalties: ${graceStatus.recordedPenaltyPoints} pt(s)"
        } else if (enforcementHealthy) {
            "Accessibility service connected · Enforcement verified"
        } else {
            "Enable Accessibility & Usage Access for reliable enforcement"
        }

        val shortExplanation = when {
            graceStatus.isInterrupted -> "Enforcement monitoring was interrupted. Restore access to avoid restricted-app penalties."
            enforcementHealthy -> "Active and monitoring restricted apps according to your schedule."
            else -> "Required to enforce app locks and verify reward sessions."
        }

        val technicalDetails = buildString {
            append(lastVerificationOrInterruption)
            if (graceStatus.statusText.isNotBlank() && graceStatus.statusText != shortExplanation) {
                append("\nService status: ${graceStatus.statusText}")
            }
            if (graceStatus.confirmedUsageDurationMs > 0L) {
                val mins = (graceStatus.confirmedUsageDurationMs / 60_000L).coerceAtLeast(1L)
                append("\nConfirmed restricted usage during interruption: $mins min")
            }
        }

        val opensUsage = graceStatus.missingAccessType == AccessibilityGraceManager.MISSING_TYPE_USAGE_ACCESS
        val actionLabel = when {
            opensUsage -> "Usage Access"
            graceStatus.missingAccessType == AccessibilityGraceManager.MISSING_TYPE_BOTH -> "Open Settings"
            else -> "Accessibility"
        }

        val appBadge = if (hasUsageAccess) "Granted" else "Required"
        val appTone = if (hasUsageAccess) StatusTone.SUCCESS else StatusTone.WARNING
        val enfBadge = when {
            graceStatus.isInterrupted -> "Interrupted"
            enforcementHealthy -> "Active"
            else -> "Disabled"
        }
        val enfTone = when {
            graceStatus.isInterrupted -> StatusTone.WARNING
            enforcementHealthy -> StatusTone.SUCCESS
            else -> StatusTone.ERROR
        }

        return PermissionsEnforcementState(
            overallBadge = overallBadge,
            overallTone = overallTone,
            appMonitoringEnabled = hasUsageAccess,
            appMonitoringSummary = monitoringSummary.ifBlank {
                if (hasUsageAccess) "Usage monitoring enabled for selected apps." else "Usage access permission is not granted yet."
            },
            enforcementEnabled = enforcementHealthy,
            enforcementSummary = graceStatus.statusText.ifBlank {
                if (enforcementHealthy) "Accessibility enforcement active" else "Accessibility service disabled"
            },
            lastVerificationOrInterruptionText = lastVerificationOrInterruption,
            isInterrupted = graceStatus.isInterrupted,
            primaryEnforcementActionLabel = actionLabel,
            opensUsageAccessSettings = opensUsage,
            appMonitoringStatusBadge = appBadge,
            appMonitoringStatusTone = appTone,
            enforcementStatusBadge = enfBadge,
            enforcementStatusTone = enfTone,
            enforcementShortExplanation = shortExplanation,
            technicalDetailsText = technicalDetails
        )
    }

    // ── Reward Path / Next Unlock Evaluator ───────────────────────────────

    fun buildRewardPathState(
        verifiedScore: Int,
        privileges: List<PrivilegeUnlockEntry>
    ): RewardPathState {
        val safeScore = verifiedScore.coerceIn(0, 100)
        val sortedPrivs = privileges.sortedBy { it.requiredScore }
        val nextLockedApp = sortedPrivs.firstOrNull { !it.unlocked }
        if (nextLockedApp != null) {
            val target = nextLockedApp.requiredScore.coerceAtLeast(1)
            val remaining = (target - safeScore).coerceAtLeast(0)
            val ratio = (safeScore.toFloat() / target.toFloat()).coerceIn(0f, 1f)
            return RewardPathState(
                nextUnlockTitle = nextLockedApp.appName,
                nextUnlockSubtitle = if (remaining > 0) {
                    "$remaining pts remaining to reach ${target}-pt threshold"
                } else {
                    nextLockedApp.reason.ifBlank { "Threshold reached · Subject to active lock rules" }
                },
                currentProgress = safeScore,
                requiredTarget = target,
                remainingAmount = remaining,
                unitLabel = "pts",
                progressRatio = ratio,
                allUnlocked = false,
                privileges = sortedPrivs
            )
        }

        return RewardPathState(
            nextUnlockTitle = "All configured privileges unlocked",
            nextUnlockSubtitle = "Maintain your daily discipline score to keep privileges open",
            currentProgress = safeScore,
            requiredTarget = 100,
            remainingAmount = 0,
            unitLabel = "pts",
            progressRatio = 1f,
            allUnlocked = true,
            privileges = sortedPrivs
        )
    }

    // ── Formatting Helpers ────────────────────────────────────────────────

    fun formatWholeNumber(value: Int): String =
        NumberFormat.getIntegerInstance(Locale.US).format(value)

    fun formatSignedPoints(points: Int): String = when {
        points > 0 -> "+${formatWholeNumber(points)} pts"
        points < 0 -> "${formatWholeNumber(points)} pts"
        else -> "0 pts"
    }

    fun formatMinutesSeconds(totalSeconds: Int): String {
        val safe = totalSeconds.coerceAtLeast(0)
        val mm = safe / 60
        val ss = safe % 60
        return String.format(Locale.US, "%02d:%02d", mm, ss)
    }

    fun formatHoursMinutesSeconds(totalMs: Long): String {
        val totalSecs = (totalMs.coerceAtLeast(0L)) / 1000L
        val hh = totalSecs / 3600L
        val mm = (totalSecs % 3600L) / 60L
        val ss = totalSecs % 60L
        return String.format(Locale.US, "%02d:%02d:%02d", hh, mm, ss)
    }

    fun formatDisplayDate(isoDate: String, timezone: String = "Asia/Kolkata"): String {
        return try {
            val parser = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
                timeZone = TimeZone.getTimeZone(timezone)
            }
            val parsed = parser.parse(isoDate)
            if (parsed != null) {
                SimpleDateFormat("EEE, MMM d", Locale.US).apply {
                    timeZone = TimeZone.getTimeZone(timezone)
                }.format(parsed)
            } else isoDate
        } catch (_: Exception) {
            isoDate
        }
    }

    fun formatShortTimestamp(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return ""
        val patterns = listOf(
            "yyyy-MM-dd'T'HH:mm:ss",
            "yyyy-MM-dd HH:mm:ss",
            "yyyy-MM-dd'T'HH:mm",
            "HH:mm:ss",
            "HH:mm"
        )
        val clean = trimmed.substringBefore(".").substringBefore("Z").substringBefore("+")
        for (p in patterns) {
            try {
                val parsed = SimpleDateFormat(p, Locale.US).parse(clean)
                if (parsed != null) {
                    return SimpleDateFormat("h:mm a", Locale.US).format(parsed)
                }
            } catch (_: Exception) {
            }
        }
        return trimmed.takeLast(8)
    }
}
