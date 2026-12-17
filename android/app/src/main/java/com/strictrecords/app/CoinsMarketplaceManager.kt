@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Collections
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.math.floor
import kotlin.math.max

/**
 * StrictRecords — Android Coins Economy & Marketplace Manager (Phase 2 + R3 Gym Heart Marketplace).
 *
 * Formulas (server-authoritative):
 *   eligible_coin_entitlement = floor(max(0, current_eligible_points_balance) / threshold)
 *   available_coins = max(0, eligible_coin_entitlement - lifetime_coins_spent)
 *   coin_debt = max(0, lifetime_coins_spent - eligible_coin_entitlement)
 *
 * Clients never mint coins or hearts locally; all purchases and refunds require authoritative
 * backend acknowledgement with persisted per-product idempotency keys.
 */
object CoinsMarketplaceManager {

    private const val PREFS = "strictrecords_marketplace_cache"
    private const val KEY_OVERVIEW_JSON = "overview_json"
    private const val KEY_RECEIPTS_JSON = "purchase_receipts_json"
    private const val KEY_PENDING_IDEM_PREFIX = "pending_idem_"

    const val PRODUCT_GYM_HEART_1 = "mkt_gym_heart_1"
    const val SLUG_GYM_HEART = "gym-mode-heart"
    const val GYM_HEART_PRICE_COINS = 3
    const val ACTIVATION_MODE_IMMEDIATE_INVENTORY = "IMMEDIATE_INVENTORY"
    const val ACTIVATION_MODE_FIRST_USE = "FIRST_USE"
    const val SCOPE_GYM_HEART = "GYM_HEART"
    const val GYM_HEART_QUANTITY_GRANTED = 1

    private val TERMINAL_REJECTION_CODES = setOf(
        "INSUFFICIENT_COINS",
        "COIN_DEBT_ACTIVE",
        "PRODUCT_UNAVAILABLE",
        "INVALID_PRODUCT",
        "REFUND_NOT_ELIGIBLE"
    )

    private val io = Executors.newSingleThreadExecutor()
    private val inFlightPurchases: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())

    data class CoinWallet(
        val currentEligiblePointsBalance: Int = 0,
        val conversionThresholdPoints: Int = 150,
        val activationWindowDays: Int = 7,
        val eligibleCoinEntitlement: Int = 0,
        val lifetimeCoinsSpent: Int = 0,
        val availableCoins: Int = 0,
        val coinDebt: Int = 0,
        val pointsToNextCoin: Int = 150
    ) {
        companion object {
            fun calculate(
                currentEligiblePointsBalance: Int,
                conversionThresholdPoints: Int = 150,
                lifetimeCoinsSpent: Int = 0,
                activationWindowDays: Int = 7
            ): CoinWallet {
                val safePoints = max(0, currentEligiblePointsBalance)
                val safeThresh = max(1, conversionThresholdPoints)
                val safeSpent = max(0, lifetimeCoinsSpent)
                val entitlement = floor(safePoints.toDouble() / safeThresh.toDouble()).toInt()
                val available = max(0, entitlement - safeSpent)
                val debt = max(0, safeSpent - entitlement)
                val remToNext = safeThresh - (safePoints % safeThresh)
                return CoinWallet(
                    currentEligiblePointsBalance = safePoints,
                    conversionThresholdPoints = safeThresh,
                    activationWindowDays = max(1, activationWindowDays),
                    eligibleCoinEntitlement = entitlement,
                    lifetimeCoinsSpent = safeSpent,
                    availableCoins = available,
                    coinDebt = debt,
                    pointsToNextCoin = remToNext
                )
            }

            fun fromJson(obj: JSONObject?): CoinWallet {
                if (obj == null) return CoinWallet()
                val pts = obj.optInt("current_eligible_points_balance", 0)
                val thresh = obj.optInt("conversion_threshold_points", 150)
                val winDays = obj.optInt("activation_window_days", 7)
                val spent = obj.optInt("lifetime_coins_spent", 0)
                return calculate(pts, thresh, spent, winDays)
            }
        }
    }

    data class GymHeartInventory(
        val weeklyIncludedHearts: Int = 3,
        val usedWeeklyHearts: Int = 0,
        val remainingWeeklyHearts: Int = (weeklyIncludedHearts - usedWeeklyHearts).coerceAtLeast(0),
        val lifetimePurchasedHearts: Int = 0,
        val lifetimePurchasedHeartsConsumed: Int = 0,
        val availablePurchasedHearts: Int = (lifetimePurchasedHearts - lifetimePurchasedHeartsConsumed).coerceAtLeast(0),
        val totalAvailableHearts: Int = remainingWeeklyHearts + availablePurchasedHearts,
        val lastResetWeekKey: String = ""
    ) {
        val purchasedHearts: Int get() = availablePurchasedHearts

        fun toJson(): JSONObject = JSONObject().apply {
            put("weekly_included_hearts", weeklyIncludedHearts)
            put("used_weekly_hearts", usedWeeklyHearts)
            put("remaining_weekly_hearts", remainingWeeklyHearts)
            put("lifetime_purchased_hearts", lifetimePurchasedHearts)
            put("lifetime_purchased_hearts_consumed", lifetimePurchasedHeartsConsumed)
            put("available_purchased_hearts", availablePurchasedHearts)
            put("purchased_hearts", availablePurchasedHearts)
            put("total_available_hearts", totalAvailableHearts)
            put("last_reset_week_key", lastResetWeekKey)
        }

        companion object {
            fun fromJson(obj: JSONObject?): GymHeartInventory {
                if (obj == null) return GymHeartInventory()
                val weeklyInc = obj.optInt("weekly_included_hearts", 3).coerceIn(0, 3)
                val usedWeekly = obj.optInt("used_weekly_hearts", 0).coerceIn(0, weeklyInc)
                val remWeekly = obj.optInt(
                    "remaining_weekly_hearts",
                    (weeklyInc - usedWeekly).coerceAtLeast(0)
                ).coerceAtLeast(0)
                val ltPurchased = obj.optInt("lifetime_purchased_hearts", 0).coerceAtLeast(0)
                val ltConsumed = obj.optInt("lifetime_purchased_hearts_consumed", 0).coerceIn(0, ltPurchased)
                val availPurch = obj.optInt(
                    "available_purchased_hearts",
                    obj.optInt("purchased_hearts", (ltPurchased - ltConsumed).coerceAtLeast(0))
                ).coerceAtLeast(0)
                val total = obj.optInt("total_available_hearts", remWeekly + availPurch).coerceAtLeast(0)
                val weekKey = obj.optString("last_reset_week_key", "")
                return GymHeartInventory(
                    weeklyIncludedHearts = weeklyInc,
                    usedWeeklyHearts = usedWeekly,
                    remainingWeeklyHearts = remWeekly,
                    lifetimePurchasedHearts = ltPurchased,
                    lifetimePurchasedHeartsConsumed = ltConsumed,
                    availablePurchasedHearts = availPurch,
                    totalAvailableHearts = total,
                    lastResetWeekKey = weekKey
                )
            }
        }
    }

    fun getCachedOverview(context: Context): JSONObject {
        val raw = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_OVERVIEW_JSON, null)
        if (!raw.isNullOrBlank()) {
            try {
                return JSONObject(raw)
            } catch (_: Exception) {
            }
        }
        return JSONObject().apply {
            put("success", false)
            put("wallet", JSONObject().apply {
                put("current_eligible_points_balance", 0)
                put("conversion_threshold_points", 150)
                put("activation_window_days", 7)
                put("eligible_coin_entitlement", 0)
                put("lifetime_coins_spent", 0)
                put("available_coins", 0)
                put("coin_debt", 0)
                put("points_to_next_coin", 150)
            })
            put("products", JSONArray())
            put("purchases", JSONArray())
            put("transactions", JSONArray())
            put("gym_hearts", GymHeartInventory().toJson())
            put("gym_heart_ledger", JSONArray())
        }
    }

    fun saveCachedOverviewPublic(context: Context, json: JSONObject) {
        saveCachedOverview(context.applicationContext, json)
    }

    fun getPendingIdempotencyKey(context: Context, productId: String): String? =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("$KEY_PENDING_IDEM_PREFIX$productId", null)
            ?.takeIf { it.isNotBlank() }

    internal fun getOrCreatePendingIdempotencyKey(context: Context, productId: String): String {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val key = "$KEY_PENDING_IDEM_PREFIX$productId"
        val existing = prefs.getString(key, null)?.takeIf { it.isNotBlank() }
        if (existing != null) return existing
        val created = "and_pur_${UUID.randomUUID().toString().replace("-", "").take(16)}"
        prefs.edit().putString(key, created).commit()
        return created
    }

    internal fun clearPendingIdempotencyKey(context: Context, productId: String) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .remove("$KEY_PENDING_IDEM_PREFIX$productId")
            .commit()
    }

    fun isPurchaseInFlight(productId: String): Boolean = inFlightPurchases.contains(productId)

    fun getReceiptHistory(context: Context): List<JSONObject> {
        val raw = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_RECEIPTS_JSON, "[]")
            .orEmpty()
        val arr = runCatching { JSONArray(raw) }.getOrDefault(JSONArray())
        val out = mutableListOf<JSONObject>()
        for (i in 0 until arr.length()) {
            arr.optJSONObject(i)?.let(out::add)
        }
        return out
    }

    fun findReceiptByPurchaseId(context: Context, purchaseId: String): JSONObject? {
        if (purchaseId.isBlank()) return null
        return getReceiptHistory(context).firstOrNull {
            it.optString("purchase_id", "") == purchaseId
        }
    }

    private fun saveReceipt(context: Context, receipt: JSONObject?) {
        if (receipt == null) return
        val purchaseId = receipt.optString("purchase_id", "").trim()
        if (purchaseId.isBlank()) return
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val existing = getReceiptHistory(context).toMutableList()
        existing.removeAll { it.optString("purchase_id", "") == purchaseId }
        existing.add(0, receipt)
        val bounded = existing.take(100)
        val arr = JSONArray()
        bounded.forEach { arr.put(it) }
        prefs.edit().putString(KEY_RECEIPTS_JSON, arr.toString()).apply()
    }

    /**
     * Checks whether the synced Marketplace cache has an ACTIVE or ACTIVATION_PENDING package
     * covering [appKey] ("YOUTUBE" or "INSTAGRAM") with positive remaining seconds.
     * Ignores IMMEDIATE_INVENTORY / GYM_HEART items.
     */
    fun evaluateLocalCachedAccess(context: Context, appKey: String): Pair<Boolean, String> {
        val norm = appKey.trim().uppercase()
        if (norm !in setOf("YOUTUBE", "INSTAGRAM")) return false to ""
        val ov = getCachedOverview(context)
        val purchases = ov.optJSONArray("purchases") ?: return false to ""
        for (i in 0 until purchases.length()) {
            val pkg = purchases.optJSONObject(i) ?: continue
            val actMode = pkg.optString("activation_mode", "")
            val prodId = pkg.optString("product_id", "")
            if (actMode.equals(ACTIVATION_MODE_IMMEDIATE_INVENTORY, ignoreCase = true) ||
                prodId == PRODUCT_GYM_HEART_1
            ) {
                continue
            }
            val st = pkg.optString("status", "").uppercase()
            if (st !in setOf("ACTIVE", "PAUSED", "ACTIVATION_PENDING", "PURCHASED")) continue
            val scopes = pkg.optJSONArray("app_scopes")
            var hasScope = false
            var isGymScopeOnly = false
            if (scopes != null) {
                for (j in 0 until scopes.length()) {
                    val s = scopes.optString(j)
                    if (s.equals(SCOPE_GYM_HEART, ignoreCase = true)) {
                        isGymScopeOnly = true
                    }
                    if (s.equals(norm, ignoreCase = true)) {
                        hasScope = true
                        break
                    }
                }
            }
            if (isGymScopeOnly && !hasScope) continue
            if (!hasScope) continue
            val remMap = pkg.optJSONObject("remaining_seconds_by_app")
            val remSec = remMap?.optInt(norm, 0) ?: pkg.optInt("remaining_seconds", 0)
            if (remSec > 0) {
                val pName = pkg.optString("product_name", "Marketplace Pass")
                return true to "Unlocked via $pName (${remSec / 60}m ${remSec % 60}s remaining)"
            }
        }
        return false to ""
    }

    private fun saveCachedOverview(context: Context, json: JSONObject) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_OVERVIEW_JSON, json.toString())
            .apply()
    }

    private fun resolveEndpoint(context: Context): String {
        val db = StrictRecordsLocalDb.getInstance(context)
        val reg = db.getDeviceRegistration()
        return reg?.optString("server_endpoint", "")?.trimEnd('/').orEmpty()
    }

    private fun openJsonConnection(
        context: Context,
        method: String,
        urlStr: String,
        body: JSONObject? = null,
        extraHeaders: Map<String, String> = emptyMap()
    ): HttpURLConnection {
        val db = StrictRecordsLocalDb.getInstance(context)
        val reg = db.getDeviceRegistration()
        val devId = reg?.optString("device_id", "android_phone").orEmpty()
        val devToken = reg?.optString("device_token", "").orEmpty()

        return (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 8000
            readTimeout = 10000
            setRequestProperty("Content-Type", "application/json")
            if (devId.isNotBlank()) setRequestProperty("X-Device-Id", devId)
            if (devToken.isNotBlank()) setRequestProperty("Authorization", "Bearer $devToken")
            extraHeaders.forEach { (k, v) -> setRequestProperty(k, v) }
            if (method == "POST") {
                doOutput = true
                outputStream.use { os ->
                    os.write((body ?: JSONObject()).toString().toByteArray(Charsets.UTF_8))
                }
            }
        }
    }

    private fun httpJsonWithStatus(
        context: Context,
        method: String,
        urlStr: String,
        body: JSONObject? = null,
        extraHeaders: Map<String, String> = emptyMap()
    ): Pair<Int, JSONObject> {
        val conn = openJsonConnection(context, method, urlStr, body, extraHeaders)
        try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            val obj = if (text.isNotBlank()) JSONObject(text) else JSONObject().put("success", code in 200..299)
            return code to obj
        } finally {
            conn.disconnect()
        }
    }

    private fun httpJsonArrayWithStatus(
        context: Context,
        urlStr: String,
        extraHeaders: Map<String, String> = emptyMap()
    ): Pair<Int, JSONArray> {
        val conn = openJsonConnection(context, "GET", urlStr, null, extraHeaders)
        try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty().trim()
            val arr = if (text.startsWith("[")) JSONArray(text) else JSONArray()
            return code to arr
        } finally {
            conn.disconnect()
        }
    }

    private fun httpJson(
        context: Context,
        method: String,
        urlStr: String,
        body: JSONObject? = null,
        extraHeaders: Map<String, String> = emptyMap()
    ): JSONObject = httpJsonWithStatus(context, method, urlStr, body, extraHeaders).second

    private fun reconcileLocalInventoryFromPayload(appCtx: Context, payload: JSONObject) {
        val heartsObj = payload.optJSONObject("gym_hearts")
            ?: payload.optJSONObject("receipt")?.optJSONObject("balance_after")
            ?: return
        runCatching {
            val db = StrictRecordsLocalDb.getInstance(appCtx)
            val snap = db.applyAuthoritativeGymHeartInventoryFromJson(heartsObj)
            val receipt = payload.optJSONObject("receipt")
            val purchase = payload.optJSONObject("purchase")
            val purchaseId = receipt?.optString("purchase_id")
                ?: purchase?.optString("purchase_id")
                ?: ""
            val txId = receipt?.optString("tx_id")
                ?: purchase?.optString("tx_id")
                ?: ""
            val granted = receipt?.optInt("gym_hearts_granted", 0)
                ?: purchase?.optInt("gym_hearts_granted", 0)
                ?: 0
            if (snap != null && purchaseId.isNotBlank() && granted > 0) {
                db.recordPurchasedGymHeartLedgerIfAbsent(
                    purchaseId = purchaseId,
                    txId = txId,
                    quantity = granted,
                    afterSnapshot = snap,
                    reason = "Purchased ${purchase?.optString("product_name", "Gym Mode Heart (+1)")}"
                )
            }
        }
    }

    private fun buildNormalizedReceipt(res: JSONObject, productId: String, idempotencyKey: String): JSONObject? {
        val explicit = res.optJSONObject("receipt")
        if (explicit != null) {
            return JSONObject(explicit.toString()).apply {
                if (!has("idempotency_key") || optString("idempotency_key").isBlank()) {
                    put("idempotency_key", idempotencyKey)
                }
                if (!has("coins") && has("price_coins_paid")) {
                    put("coins", -optInt("price_coins_paid", 0))
                }
                if (!has("coin_delta") && has("price_coins_paid")) {
                    put("coin_delta", -optInt("price_coins_paid", 0))
                }
                if (!has("balance_after") && res.has("gym_hearts")) {
                    put("balance_after", res.optJSONObject("gym_hearts"))
                }
            }
        }
        val purchase = res.optJSONObject("purchase") ?: return null
        val pId = purchase.optString("purchase_id", "").ifBlank { return null }
        val paid = purchase.optInt("price_coins_paid", 0)
        val actMode = purchase.optString(
            "activation_mode",
            if (productId == PRODUCT_GYM_HEART_1) ACTIVATION_MODE_IMMEDIATE_INVENTORY else ACTIVATION_MODE_FIRST_USE
        )
        val isHeart = actMode.equals(ACTIVATION_MODE_IMMEDIATE_INVENTORY, ignoreCase = true) ||
            purchase.optString("product_id", productId) == PRODUCT_GYM_HEART_1
        return JSONObject().apply {
            put("purchase_id", pId)
            put("product_id", purchase.optString("product_id", productId))
            put("product_name", purchase.optString("product_name", if (isHeart) "Gym Mode Heart (+1)" else "Marketplace Pass"))
            put("price_coins_paid", paid)
            put("coin_delta", -paid)
            put("coins", -paid)
            put("tx_id", purchase.optString("tx_id", res.optString("tx_id", "")))
            put("idempotency_key", purchase.optString("idempotency_key", idempotencyKey))
            put("status", purchase.optString("status", if (isHeart) "PURCHASED" else "ACTIVATION_PENDING"))
            put("activation_mode", actMode)
            put("gym_hearts_granted", purchase.optInt("gym_hearts_granted", if (isHeart) 1 else 0))
            put("purchased_at", purchase.optString("purchased_at", ""))
            res.optJSONObject("gym_hearts")?.let { put("balance_after", it) }
        }
    }

    private fun mergePurchaseIntoCachedOverview(appCtx: Context, res: JSONObject) {
        val current = getCachedOverview(appCtx)
        current.put("success", true)
        res.optJSONObject("wallet")?.let { current.put("wallet", it) }
        res.optJSONObject("gym_hearts")?.let { current.put("gym_hearts", it) }
        res.optJSONObject("receipt")?.optJSONObject("balance_after")?.let {
            if (!res.has("gym_hearts")) current.put("gym_hearts", it)
        }
        res.optJSONObject("purchase")?.let { newPurchase ->
            val pId = newPurchase.optString("purchase_id", "")
            val existingArr = current.optJSONArray("purchases") ?: JSONArray()
            val updatedArr = JSONArray()
            updatedArr.put(newPurchase)
            for (i in 0 until existingArr.length()) {
                val item = existingArr.optJSONObject(i) ?: continue
                if (pId.isBlank() || item.optString("purchase_id", "") != pId) {
                    updatedArr.put(item)
                }
            }
            current.put("purchases", updatedArr)
        }
        saveCachedOverview(appCtx, current)
    }

    fun fetchOverviewAsync(context: Context, onComplete: (JSONObject) -> Unit) {
        val appCtx = context.applicationContext
        io.execute {
            val endpoint = resolveEndpoint(appCtx)
            var result: JSONObject? = null
            if (endpoint.isNotBlank()) {
                try {
                    val (code, res) = httpJsonWithStatus(
                        appCtx,
                        "GET",
                        "$endpoint/api/marketplace/overview?account_id=user_lok"
                    )
                    if (code in 200..299 && res.optBoolean("success", false)) {
                        if (!res.has("gym_hearts")) {
                            res.put("gym_hearts", GymHeartInventory().toJson())
                        }
                        if (!res.has("gym_heart_ledger")) {
                            res.put("gym_heart_ledger", JSONArray())
                        }
                        saveCachedOverview(appCtx, res)
                        reconcileLocalInventoryFromPayload(appCtx, res)
                        result = res
                    }
                } catch (_: Exception) {
                }
            }
            if (result == null && SupabaseConfig.isCloudSyncEnabled(appCtx) && SupabaseAuthManager.isSignedIn(appCtx)) {
                try {
                    val base = SupabaseConfig.getSupabaseUrl(appCtx).trimEnd('/')
                    val anon = SupabaseConfig.getPublishableKey(appCtx)
                    val jwt = SupabaseAuthManager.ensureValidAccessToken(appCtx).orEmpty()
                    val hdrs = mapOf("apikey" to anon, "Authorization" to "Bearer $jwt")
                    val (wCode, wallet) = httpJsonWithStatus(appCtx, "POST", "$base/rest/v1/rpc/get_coin_wallet", JSONObject(), hdrs)
                    val (pCode, products) = httpJsonArrayWithStatus(
                        appCtx,
                        "$base/rest/v1/marketplace_products?is_active=eq.true&order=sort_order.asc",
                        hdrs
                    )
                    val (purCode, purchases) = httpJsonArrayWithStatus(
                        appCtx,
                        "$base/rest/v1/marketplace_purchases?order=purchased_at.desc&limit=50",
                        hdrs
                    )
                    val (txCode, transactions) = httpJsonArrayWithStatus(
                        appCtx,
                        "$base/rest/v1/coin_transactions?order=created_at.desc&limit=50",
                        hdrs
                    )
                    val (ghCode, gymHearts) = httpJsonWithStatus(
                        appCtx,
                        "POST",
                        "$base/rest/v1/rpc/get_gym_heart_inventory",
                        JSONObject(),
                        hdrs
                    )
                    val (ghlCode, gymHeartLedger) = httpJsonArrayWithStatus(
                        appCtx,
                        "$base/rest/v1/gym_heart_ledger?order=created_at.desc&limit=50",
                        hdrs
                    )
                    val prior = getCachedOverview(appCtx)
                    val combined = JSONObject().apply {
                        put("success", wCode in 200..299)
                        put("wallet", if (wCode in 200..299) wallet else prior.optJSONObject("wallet") ?: wallet)
                        put("products", if (pCode in 200..299) products else prior.optJSONArray("products") ?: JSONArray())
                        put("purchases", if (purCode in 200..299) purchases else prior.optJSONArray("purchases") ?: JSONArray())
                        put("transactions", if (txCode in 200..299) transactions else prior.optJSONArray("transactions") ?: JSONArray())
                        put(
                            "gym_hearts",
                            if (ghCode in 200..299 && gymHearts.has("total_available_hearts")) {
                                gymHearts
                            } else {
                                prior.optJSONObject("gym_hearts") ?: GymHeartInventory().toJson()
                            }
                        )
                        put(
                            "gym_heart_ledger",
                            if (ghlCode in 200..299) gymHeartLedger else prior.optJSONArray("gym_heart_ledger") ?: JSONArray()
                        )
                    }
                    saveCachedOverview(appCtx, combined)
                    reconcileLocalInventoryFromPayload(appCtx, combined)
                    result = combined
                } catch (_: Exception) {
                }
            }
            onComplete(result ?: getCachedOverview(appCtx))
        }
    }

    fun purchaseProductAsync(
        context: Context,
        productId: String,
        onComplete: (Boolean, String, JSONObject?) -> Unit
    ) {
        val appCtx = context.applicationContext
        if (!inFlightPurchases.add(productId)) {
            onComplete(false, "Purchase already in progress for $productId", null)
            return
        }
        val idem = getOrCreatePendingIdempotencyKey(appCtx, productId)
        io.execute {
            try {
                val endpoint = resolveEndpoint(appCtx)
                if (endpoint.isNotBlank()) {
                    try {
                        val payload = JSONObject().apply {
                            put("product_id", productId)
                            put("idempotency_key", idem)
                            put("account_id", "user_lok")
                        }
                        val (code, res) = httpJsonWithStatus(appCtx, "POST", "$endpoint/api/marketplace/purchase", payload)
                        val ok = code in 200..299 && res.optBoolean("success", false)
                        if (ok) {
                            clearPendingIdempotencyKey(appCtx, productId)
                            val normalizedReceipt = buildNormalizedReceipt(res, productId, idem)
                            if (normalizedReceipt != null) {
                                res.put("receipt", normalizedReceipt)
                                saveReceipt(appCtx, normalizedReceipt)
                            }
                            mergePurchaseIntoCachedOverview(appCtx, res)
                            reconcileLocalInventoryFromPayload(appCtx, res)
                            try {
                                val (ovCode, ov) = httpJsonWithStatus(
                                    appCtx,
                                    "GET",
                                    "$endpoint/api/marketplace/overview?account_id=user_lok"
                                )
                                if (ovCode in 200..299 && ov.optBoolean("success", false)) {
                                    saveCachedOverview(appCtx, ov)
                                    reconcileLocalInventoryFromPayload(appCtx, ov)
                                }
                            } catch (_: Exception) {
                            }
                            val isHeart = productId == PRODUCT_GYM_HEART_1 ||
                                normalizedReceipt?.optString("activation_mode") == ACTIVATION_MODE_IMMEDIATE_INVENTORY
                            val msg = if (isHeart) {
                                "Gym Mode Heart (+1) added to inventory"
                            } else {
                                "Package purchased (activated on first use)"
                            }
                            onComplete(true, msg, res)
                            return@execute
                        } else {
                            val errCode = res.optString("code", "").uppercase()
                            val isTerminal = code in 400..499 || errCode in TERMINAL_REJECTION_CODES
                            if (isTerminal) {
                                clearPendingIdempotencyKey(appCtx, productId)
                            }
                            val msg = res.optString("error", errCode.ifBlank { "Purchase rejected" })
                            if (code < 500) {
                                onComplete(false, msg, res)
                                return@execute
                            }
                        }
                    } catch (_: Exception) {
                        // Retryable network/transport error: keep pending_idem_<productId> persisted!
                    }
                }
                if (SupabaseConfig.isCloudSyncEnabled(appCtx) && SupabaseAuthManager.isSignedIn(appCtx)) {
                    try {
                        val base = SupabaseConfig.getSupabaseUrl(appCtx).trimEnd('/')
                        val anon = SupabaseConfig.getPublishableKey(appCtx)
                        val jwt = SupabaseAuthManager.ensureValidAccessToken(appCtx).orEmpty()
                        val hdrs = mapOf("apikey" to anon, "Authorization" to "Bearer $jwt")
                        val payload = JSONObject().apply {
                            put("p_product_id", productId)
                            put("p_idempotency_key", idem)
                            put("p_device_id", "android_phone")
                        }
                        val (code, res) = httpJsonWithStatus(
                            appCtx,
                            "POST",
                            "$base/rest/v1/rpc/purchase_marketplace_product",
                            payload,
                            hdrs
                        )
                        val ok = code in 200..299 && res.optBoolean("success", false)
                        if (ok) {
                            clearPendingIdempotencyKey(appCtx, productId)
                            val normalizedReceipt = buildNormalizedReceipt(res, productId, idem)
                            if (normalizedReceipt != null) {
                                res.put("receipt", normalizedReceipt)
                                saveReceipt(appCtx, normalizedReceipt)
                            }
                            mergePurchaseIntoCachedOverview(appCtx, res)
                            reconcileLocalInventoryFromPayload(appCtx, res)
                            val isHeart = productId == PRODUCT_GYM_HEART_1 ||
                                normalizedReceipt?.optString("activation_mode") == ACTIVATION_MODE_IMMEDIATE_INVENTORY
                            val msg = if (isHeart) {
                                "Gym Mode Heart (+1) added to inventory"
                            } else {
                                "Package purchased via cloud"
                            }
                            onComplete(true, msg, res)
                            return@execute
                        } else {
                            val errCode = res.optString("code", "").uppercase()
                            if (code in 400..499 || errCode in TERMINAL_REJECTION_CODES) {
                                clearPendingIdempotencyKey(appCtx, productId)
                            }
                            onComplete(false, res.optString("error", errCode.ifBlank { "Purchase failed" }), res)
                            return@execute
                        }
                    } catch (e: Exception) {
                        // Retryable network error: preserve pending_idem_<productId>
                        onComplete(false, e.message ?: "Cloud purchase failed", null)
                        return@execute
                    }
                }
                onComplete(false, "Authoritative backend unreachable. Connect to Windows PC or Supabase to purchase.", null)
            } finally {
                inFlightPurchases.remove(productId)
            }
        }
    }

    fun refundPurchaseAsync(
        context: Context,
        purchaseId: String,
        onComplete: (Boolean, String) -> Unit
    ) {
        val appCtx = context.applicationContext
        val cachedPurchases = getCachedOverview(appCtx).optJSONArray("purchases")
        if (cachedPurchases != null) {
            for (i in 0 until cachedPurchases.length()) {
                val p = cachedPurchases.optJSONObject(i) ?: continue
                if (p.optString("purchase_id", "") == purchaseId) {
                    val isImmediate = p.optString("activation_mode", "")
                        .equals(ACTIVATION_MODE_IMMEDIATE_INVENTORY, ignoreCase = true) ||
                        p.optString("product_id", "") == PRODUCT_GYM_HEART_1
                    if (isImmediate) {
                        onComplete(
                            false,
                            "Immediate inventory Gym Mode Heart purchases are credited immediately and cannot be refunded."
                        )
                        return
                    }
                }
            }
        }
        val idem = "and_ref_${purchaseId}_${UUID.randomUUID().toString().take(8)}"
        io.execute {
            val endpoint = resolveEndpoint(appCtx)
            if (endpoint.isBlank()) {
                onComplete(false, "Connect to backend PC to request a refund.")
                return@execute
            }
            try {
                val res = httpJson(
                    appCtx,
                    "POST",
                    "$endpoint/api/marketplace/refund",
                    JSONObject().apply {
                        put("purchase_id", purchaseId)
                        put("idempotency_key", idem)
                        put("account_id", "user_lok")
                    }
                )
                val ok = res.optBoolean("success", false)
                onComplete(ok, if (ok) "Refunded Coins back to wallet" else res.optString("error", "Refund denied"))
            } catch (e: Exception) {
                onComplete(false, e.message ?: "Refund failed")
            }
        }
    }

    fun updateAdminSettingsAsync(
        context: Context,
        thresholdPoints: Int,
        youtubeCoins: Int,
        instagramCoins: Int,
        comboCoins: Int,
        onComplete: (Boolean, String) -> Unit
    ) {
        val appCtx = context.applicationContext
        io.execute {
            val endpoint = resolveEndpoint(appCtx)
            if (endpoint.isBlank()) {
                onComplete(false, "Connect to backend PC to save Admin Marketplace prices.")
                return@execute
            }
            try {
                val payload = JSONObject().apply {
                    put("account_id", "user_lok")
                    put("conversion_threshold_points", thresholdPoints)
                    put("products", JSONArray().apply {
                        put(JSONObject().apply { put("product_id", "mkt_youtube_15m"); put("price_coins", youtubeCoins) })
                        put(JSONObject().apply { put("product_id", "mkt_instagram_15m"); put("price_coins", instagramCoins) })
                        put(JSONObject().apply { put("product_id", "mkt_social_combo_15m"); put("price_coins", comboCoins) })
                    })
                }
                val res = httpJson(appCtx, "POST", "$endpoint/api/marketplace/admin/settings", payload)
                val ok = res.optBoolean("success", false)
                onComplete(ok, if (ok) "Marketplace settings updated" else res.optString("error", "Save failed"))
            } catch (e: Exception) {
                onComplete(false, e.message ?: "Save failed")
            }
        }
    }

    internal fun resetForTesting(context: Context) {
        inFlightPurchases.clear()
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }
}
