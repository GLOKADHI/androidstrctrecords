@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.math.floor
import kotlin.math.max

/**
 * StrictRecords — Android Coins Economy & Marketplace Manager (Phase 2).
 *
 * Formulas (server-authoritative):
 *   eligible_coin_entitlement = floor(max(0, current_eligible_points_balance) / threshold)
 *   available_coins = max(0, eligible_coin_entitlement - lifetime_coins_spent)
 *   coin_debt = max(0, lifetime_coins_spent - eligible_coin_entitlement)
 *
 * Clients never mint coins locally; all purchases and refunds require authoritative
 * backend acknowledgement with idempotency keys.
 */
object CoinsMarketplaceManager {

    private const val PREFS = "strictrecords_marketplace_cache"
    private const val KEY_OVERVIEW_JSON = "overview_json"
    private val io = Executors.newSingleThreadExecutor()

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

    fun getCachedOverview(context: Context): JSONObject {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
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
        }
    }

    fun saveCachedOverviewPublic(context: Context, json: JSONObject) {
        saveCachedOverview(context, json)
    }

    /**
     * Checks whether the synced Marketplace cache has an ACTIVE or ACTIVATION_PENDING package
     * covering [appKey] ("YOUTUBE" or "INSTAGRAM") with positive remaining seconds.
     */
    fun evaluateLocalCachedAccess(context: Context, appKey: String): Pair<Boolean, String> {
        val norm = appKey.trim().uppercase()
        if (norm !in setOf("YOUTUBE", "INSTAGRAM")) return false to ""
        val ov = getCachedOverview(context)
        val purchases = ov.optJSONArray("purchases") ?: return false to ""
        for (i in 0 until purchases.length()) {
            val pkg = purchases.optJSONObject(i) ?: continue
            val st = pkg.optString("status", "").uppercase()
            if (st !in setOf("ACTIVE", "PAUSED", "ACTIVATION_PENDING", "PURCHASED")) continue
            val scopes = pkg.optJSONArray("app_scopes")
            var hasScope = false
            if (scopes != null) {
                for (j in 0 until scopes.length()) {
                    if (scopes.optString(j).equals(norm, ignoreCase = true)) {
                        hasScope = true
                        break
                    }
                }
            }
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
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_OVERVIEW_JSON, json.toString())
            .apply()
    }

    private fun resolveEndpoint(context: Context): String {
        val db = StrictRecordsLocalDb.getInstance(context)
        val reg = db.getDeviceRegistration()
        return reg?.optString("server_endpoint", "")?.trimEnd('/').orEmpty()
    }

    private fun httpJson(
        context: Context,
        method: String,
        urlStr: String,
        body: JSONObject? = null,
        extraHeaders: Map<String, String> = emptyMap()
    ): JSONObject {
        val db = StrictRecordsLocalDb.getInstance(context)
        val reg = db.getDeviceRegistration()
        val devId = reg?.optString("device_id", "android_phone").orEmpty()
        val devToken = reg?.optString("device_token", "").orEmpty()

        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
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
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
        val text = stream.bufferedReader().use { it.readText() }
        return if (text.isNotBlank()) JSONObject(text) else JSONObject().put("success", code in 200..299)
    }

    fun fetchOverviewAsync(context: Context, onComplete: (JSONObject) -> Unit) {
        val appCtx = context.applicationContext
        io.execute {
            val endpoint = resolveEndpoint(appCtx)
            var result: JSONObject? = null
            if (endpoint.isNotBlank()) {
                try {
                    val res = httpJson(appCtx, "GET", "$endpoint/api/marketplace/overview?account_id=user_lok")
                    if (res.optBoolean("success", false)) {
                        result = res
                        saveCachedOverview(appCtx, res)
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
                    val wallet = httpJson(appCtx, "POST", "$base/rest/v1/rpc/get_coin_wallet", JSONObject(), hdrs)
                    val combined = getCachedOverview(appCtx).apply {
                        put("success", true)
                        put("wallet", wallet)
                    }
                    saveCachedOverview(appCtx, combined)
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
        val idem = "and_pur_${UUID.randomUUID().toString().replace("-", "").take(16)}"
        io.execute {
            val endpoint = resolveEndpoint(appCtx)
            if (endpoint.isNotBlank()) {
                try {
                    val payload = JSONObject().apply {
                        put("product_id", productId)
                        put("idempotency_key", idem)
                        put("account_id", "user_lok")
                    }
                    val res = httpJson(appCtx, "POST", "$endpoint/api/marketplace/purchase", payload)
                    if (res.optBoolean("success", false)) {
                        try {
                            val ov = httpJson(appCtx, "GET", "$endpoint/api/marketplace/overview?account_id=user_lok")
                            if (ov.optBoolean("success", false)) saveCachedOverview(appCtx, ov)
                        } catch (_: Exception) {}
                        onComplete(true, "Package purchased (activated on first use)", res)
                        return@execute
                    } else {
                        onComplete(false, res.optString("error", "Purchase rejected"), res)
                        return@execute
                    }
                } catch (_: Exception) {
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
                    val res = httpJson(appCtx, "POST", "$base/rest/v1/rpc/purchase_marketplace_product", payload, hdrs)
                    val ok = res.optBoolean("success", false)
                    onComplete(ok, if (ok) "Package purchased via cloud" else res.optString("code", "Purchase failed"), res)
                    return@execute
                } catch (e: Exception) {
                    onComplete(false, e.message ?: "Cloud purchase failed", null)
                    return@execute
                }
            }
            onComplete(false, "Authoritative backend unreachable. Connect to Windows PC or Supabase to purchase.", null)
        }
    }

    fun refundPurchaseAsync(
        context: Context,
        purchaseId: String,
        onComplete: (Boolean, String) -> Unit
    ) {
        val appCtx = context.applicationContext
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
}
