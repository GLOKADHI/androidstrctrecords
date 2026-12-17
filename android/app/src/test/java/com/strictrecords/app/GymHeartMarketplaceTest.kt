package com.strictrecords.app

import android.content.ContentValues
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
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
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.TimeZone
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class GymHeartMarketplaceTest {

    private class LoopbackHttpServer(
        private val handler: (method: String, path: String, body: String) -> Pair<Int, JSONObject>
    ) {
        private val serverSocket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        private val running = AtomicBoolean(true)
        private val pool = Executors.newCachedThreadPool()
        val port: Int get() = serverSocket.localPort

        fun start() {
            pool.execute {
                while (running.get() && !serverSocket.isClosed) {
                    try {
                        val client = serverSocket.accept()
                        pool.execute { handleClient(client) }
                    } catch (_: Exception) {
                    }
                }
            }
        }

        fun stop() {
            running.set(false)
            runCatching { serverSocket.close() }
            runCatching { pool.shutdownNow() }
        }

        private fun handleClient(socket: Socket) {
            socket.use { s ->
                s.soTimeout = 10_000
                val inp = BufferedInputStream(s.getInputStream())
                val reqLine = readLineAscii(inp) ?: return
                val parts = reqLine.split(" ")
                val method = parts.getOrElse(0) { "GET" }.uppercase()
                val rawTarget = parts.getOrElse(1) { "/" }
                val path = rawTarget.substringBefore("?")

                var contentLength = 0
                while (true) {
                    val hdr = readLineAscii(inp) ?: break
                    if (hdr.isEmpty()) break
                    val idx = hdr.indexOf(':')
                    if (idx > 0 && hdr.substring(0, idx).trim().equals("Content-Length", ignoreCase = true)) {
                        contentLength = hdr.substring(idx + 1).trim().toIntOrNull() ?: 0
                    }
                }

                val bodyBytes = if (contentLength > 0) {
                    val buf = ByteArray(contentLength)
                    var read = 0
                    while (read < contentLength) {
                        val n = inp.read(buf, read, contentLength - read)
                        if (n <= 0) break
                        read += n
                    }
                    String(buf, 0, read, Charsets.UTF_8)
                } else {
                    ""
                }

                val (statusCode, json) = handler(method, path, bodyBytes)
                val respBytes = json.toString().toByteArray(Charsets.UTF_8)
                val statusText = when (statusCode) {
                    200 -> "OK"
                    400 -> "Bad Request"
                    503 -> "Service Unavailable"
                    else -> "Status"
                }
                val header = "HTTP/1.1 $statusCode $statusText\r\n" +
                    "Content-Type: application/json; charset=utf-8\r\n" +
                    "Content-Length: ${respBytes.size}\r\n" +
                    "Connection: close\r\n\r\n"
                val out = s.getOutputStream()
                out.write(header.toByteArray(Charsets.US_ASCII))
                out.write(respBytes)
                out.flush()
            }
        }

        private fun readLineAscii(inp: BufferedInputStream): String? {
            val baos = ByteArrayOutputStream()
            while (true) {
                val b = inp.read()
                if (b == -1) {
                    return if (baos.size() == 0) null else baos.toString("US-ASCII")
                }
                if (b == '\n'.code) {
                    val bytes = baos.toByteArray()
                    val len = if (bytes.isNotEmpty() && bytes.last() == '\r'.code.toByte()) bytes.size - 1 else bytes.size
                    return String(bytes, 0, len, Charsets.US_ASCII)
                }
                baos.write(b)
            }
        }
    }

    private lateinit var context: Context
    private lateinit var db: StrictRecordsLocalDb
    private var server: LoopbackHttpServer? = null

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(StrictRecordsLocalDb.DATABASE_NAME)
        StrictRecordsLocalDb.resetForTesting()
        CoinsMarketplaceManager.resetForTesting(context)
        GymModeWeeklyResetManager.resetForTesting(context)
        db = StrictRecordsLocalDb.getInstance(context)
    }

    @After
    fun tearDown() {
        runCatching { server?.stop() }
        server = null
        CoinsMarketplaceManager.resetForTesting(context)
        GymModeWeeklyResetManager.resetForTesting(context)
        StrictRecordsLocalDb.resetForTesting()
    }

    private fun registerLoopbackServer(port: Int) {
        val cv = ContentValues().apply {
            put("device_id", "android_test_dev")
            put("account_id", "user_lok")
            put("device_name", "Test Phone")
            put("device_type", "ANDROID")
            put("server_endpoint", "http://127.0.0.1:$port")
            put("paired_pc_name", "Test PC")
            put("device_token", "test_token")
            put("registered_at", "2026-12-17T10:00:00+05:30")
            put("status", "REGISTERED")
        }
        db.writableDatabase.insert("device_registration", null, cv)
    }

    private fun buildOverviewPayload(
        availableCoins: Int,
        weeklyIncluded: Int = 3,
        usedWeekly: Int = 0,
        lifetimePurchased: Int = 0,
        lifetimeConsumed: Int = 0,
        purchases: JSONArray = JSONArray()
    ): JSONObject {
        val remWeekly = (weeklyIncluded - usedWeekly).coerceAtLeast(0)
        val availPurch = (lifetimePurchased - lifetimeConsumed).coerceAtLeast(0)
        val totalHearts = remWeekly + availPurch
        val spent = 0
        val pts = (availableCoins + spent) * 150
        return JSONObject().apply {
            put("success", true)
            put("wallet", JSONObject().apply {
                put("current_eligible_points_balance", pts)
                put("conversion_threshold_points", 150)
                put("activation_window_days", 7)
                put("eligible_coin_entitlement", availableCoins + spent)
                put("lifetime_coins_spent", spent)
                put("available_coins", availableCoins)
                put("coin_debt", 0)
                put("points_to_next_coin", 150)
            })
            put("products", JSONArray().apply {
                put(JSONObject().apply {
                    put("product_id", CoinsMarketplaceManager.PRODUCT_GYM_HEART_1)
                    put("slug", CoinsMarketplaceManager.SLUG_GYM_HEART)
                    put("name", "Gym Mode Heart (+1)")
                    put("price_coins", 3)
                    put("duration_minutes", 0)
                    put("duration_seconds_per_app", 0)
                    put("activation_mode", CoinsMarketplaceManager.ACTIVATION_MODE_IMMEDIATE_INVENTORY)
                    put("quantity_granted", 1)
                    put("app_scopes", JSONArray().put("GYM_HEART"))
                })
            })
            put("purchases", purchases)
            put("transactions", JSONArray())
            put("gym_hearts", JSONObject().apply {
                put("weekly_included_hearts", weeklyIncluded)
                put("used_weekly_hearts", usedWeekly)
                put("remaining_weekly_hearts", remWeekly)
                put("lifetime_purchased_hearts", lifetimePurchased)
                put("lifetime_purchased_hearts_consumed", lifetimeConsumed)
                put("available_purchased_hearts", availPurch)
                put("purchased_hearts", availPurch)
                put("total_available_hearts", totalHearts)
                put("last_reset_week_key", "2026-12-14")
            })
            put("gym_heart_ledger", JSONArray())
        }
    }

    @Test
    fun threeCoinPurchase_succeedsReconcilesInventoryAndCachesReceipt() {
        val observedIdems = CopyOnWriteArrayList<String>()
        val purchasedState = AtomicInteger(0)

        val srv = LoopbackHttpServer { _, path, rawBody ->
            if (path == "/api/marketplace/overview") {
                val pCount = purchasedState.get()
                val purArr = JSONArray()
                if (pCount > 0) {
                    purArr.put(JSONObject().apply {
                        put("purchase_id", "mkt_pur_heart_01")
                        put("product_id", CoinsMarketplaceManager.PRODUCT_GYM_HEART_1)
                        put("product_name", "Gym Mode Heart (+1)")
                        put("price_coins_paid", 3)
                        put("coins", -3)
                        put("coin_delta", -3)
                        put("tx_id", "coin_tx_01")
                        put("status", "PURCHASED")
                        put("activation_mode", "IMMEDIATE_INVENTORY")
                        put("gym_hearts_granted", 1)
                        put("purchased_at", "2026-12-17T12:00:00+05:30")
                    })
                }
                200 to buildOverviewPayload(
                    availableCoins = if (pCount > 0) 2 else 5,
                    lifetimePurchased = pCount,
                    purchases = purArr
                )
            } else {
                val body = JSONObject(rawBody)
                val idem = body.getString("idempotency_key")
                observedIdems.add(idem)
                purchasedState.set(1)
                val heartsAfter = JSONObject().apply {
                    put("weekly_included_hearts", 3)
                    put("used_weekly_hearts", 0)
                    put("remaining_weekly_hearts", 3)
                    put("lifetime_purchased_hearts", 1)
                    put("lifetime_purchased_hearts_consumed", 0)
                    put("available_purchased_hearts", 1)
                    put("purchased_hearts", 1)
                    put("total_available_hearts", 4)
                    put("last_reset_week_key", "2026-12-14")
                }
                val purchaseObj = JSONObject().apply {
                    put("purchase_id", "mkt_pur_heart_01")
                    put("product_id", CoinsMarketplaceManager.PRODUCT_GYM_HEART_1)
                    put("product_name", "Gym Mode Heart (+1)")
                    put("price_coins_paid", 3)
                    put("coins", -3)
                    put("coin_delta", -3)
                    put("tx_id", "coin_tx_01")
                    put("idempotency_key", idem)
                    put("status", "PURCHASED")
                    put("activation_mode", "IMMEDIATE_INVENTORY")
                    put("gym_hearts_granted", 1)
                    put("app_scopes", JSONArray().put("GYM_HEART"))
                    put("purchased_at", "2026-12-17T12:00:00+05:30")
                }
                val receiptObj = JSONObject().apply {
                    put("purchase_id", "mkt_pur_heart_01")
                    put("product_id", CoinsMarketplaceManager.PRODUCT_GYM_HEART_1)
                    put("product_name", "Gym Mode Heart (+1)")
                    put("price_coins_paid", 3)
                    put("coin_delta", -3)
                    put("coins", -3)
                    put("tx_id", "coin_tx_01")
                    put("idempotency_key", idem)
                    put("status", "PURCHASED")
                    put("activation_mode", "IMMEDIATE_INVENTORY")
                    put("gym_hearts_granted", 1)
                    put("purchased_at", "2026-12-17T12:00:00+05:30")
                    put("balance_after", heartsAfter)
                }
                200 to JSONObject().apply {
                    put("success", true)
                    put("purchase", purchaseObj)
                    put("receipt", receiptObj)
                    put("wallet", JSONObject().apply {
                        put("current_eligible_points_balance", 750)
                        put("conversion_threshold_points", 150)
                        put("activation_window_days", 7)
                        put("eligible_coin_entitlement", 5)
                        put("lifetime_coins_spent", 3)
                        put("available_coins", 2)
                        put("coin_debt", 0)
                        put("points_to_next_coin", 150)
                    })
                    put("gym_hearts", heartsAfter)
                }
            }
        }
        server = srv
        srv.start()
        registerLoopbackServer(srv.port)

        val latch = CountDownLatch(1)
        var okOut = false
        var msgOut = ""
        var resOut: JSONObject? = null
        CoinsMarketplaceManager.purchaseProductAsync(context, CoinsMarketplaceManager.PRODUCT_GYM_HEART_1) { ok, msg, res ->
            okOut = ok
            msgOut = msg
            resOut = res
            latch.countDown()
        }
        assertTrue(latch.await(10, TimeUnit.SECONDS))
        assertTrue("Expected purchase success, got: $msgOut", okOut)
        assertNotNull(resOut)
        assertEquals(1, observedIdems.size)
        // Pending key cleared after backend ack
        assertNull(CoinsMarketplaceManager.getPendingIdempotencyKey(context, CoinsMarketplaceManager.PRODUCT_GYM_HEART_1))

        // Inventory reconciled in SQLite without 3-heart clamp
        val inv = db.getGymHeartInventory()
        assertEquals(3, inv.remainingWeeklyHearts)
        assertEquals(1, inv.availablePurchasedHearts)
        assertEquals(4, inv.totalAvailableHearts)
        assertEquals(4, db.getGymModeLives())
        assertEquals(4, db.getGymHearts())

        // Receipt persisted in local cache
        val receipt = CoinsMarketplaceManager.findReceiptByPurchaseId(context, "mkt_pur_heart_01")
        assertNotNull(receipt)
        assertEquals(-3, receipt!!.getInt("coins"))
        assertEquals(-3, receipt.getInt("coin_delta"))
        assertEquals(1, receipt.getInt("gym_hearts_granted"))
        assertEquals("coin_tx_01", receipt.getString("tx_id"))

        // IMMEDIATE_INVENTORY / GYM_HEART never unlocks YouTube or Instagram
        assertFalse(CoinsMarketplaceManager.evaluateLocalCachedAccess(context, "YOUTUBE").first)
        assertFalse(CoinsMarketplaceManager.evaluateLocalCachedAccess(context, "INSTAGRAM").first)

        // Refund blocked for IMMEDIATE_INVENTORY
        val refLatch = CountDownLatch(1)
        var refOk = true
        var refMsg = ""
        CoinsMarketplaceManager.refundPurchaseAsync(context, "mkt_pur_heart_01") { ok, msg ->
            refOk = ok
            refMsg = msg
            refLatch.countDown()
        }
        assertTrue(refLatch.await(5, TimeUnit.SECONDS))
        assertFalse(refOk)
        assertTrue(refMsg.contains("cannot be refunded", ignoreCase = true))

        // Firestore sync payload verification
        val syncWrites = AndroidExtendedChildSync.buildR3PendingWrites(context, db, "uid_student_1", "android_dev_1")
        val invSync = syncWrites.firstOrNull { it.first == "workouts" && it.second == "gym_heart_inventory_current" }
        assertNotNull(invSync)
        assertEquals(4, invSync!!.third.getInt("total_available_hearts"))
        assertEquals(1, invSync.third.getInt("available_purchased_hearts"))

        val purSync = syncWrites.firstOrNull { it.first == "coins_rewards" && it.second == "mkt_pur_mkt_pur_heart_01" }
        assertNotNull(purSync)
        assertEquals(-3, purSync!!.third.getInt("coins"))
        assertEquals(-3, purSync.third.getInt("coin_delta"))
        assertEquals(1, purSync.third.getInt("gym_hearts_granted"))
        assertEquals("coin_tx_01", purSync.third.getString("tx_id"))
        assertEquals("uid_student_1", purSync.third.getString("owner_uid"))
    }

    @Test
    fun retryAfterTransientError_reusesSamePersistedIdempotencyKeyUntilAck() {
        val observedIdems = CopyOnWriteArrayList<String>()
        val attempt = AtomicInteger(0)

        val srv = LoopbackHttpServer { _, path, rawBody ->
            if (path == "/api/marketplace/overview") {
                200 to buildOverviewPayload(availableCoins = 2, lifetimePurchased = 1)
            } else {
                val body = JSONObject(rawBody)
                val idem = body.getString("idempotency_key")
                observedIdems.add(idem)
                if (attempt.incrementAndGet() == 1) {
                    // Transient 503 failure: client MUST keep pending_idem_mkt_gym_heart_1
                    503 to JSONObject().put("success", false).put("error", "Temporary outage")
                } else {
                    200 to JSONObject().apply {
                        put("success", true)
                        put("purchase", JSONObject().apply {
                            put("purchase_id", "mkt_pur_retry_1")
                            put("product_id", CoinsMarketplaceManager.PRODUCT_GYM_HEART_1)
                            put("product_name", "Gym Mode Heart (+1)")
                            put("price_coins_paid", 3)
                            put("tx_id", "coin_tx_retry_1")
                            put("idempotency_key", idem)
                            put("status", "PURCHASED")
                            put("activation_mode", "IMMEDIATE_INVENTORY")
                            put("gym_hearts_granted", 1)
                        })
                        put("gym_hearts", JSONObject().apply {
                            put("weekly_included_hearts", 3)
                            put("used_weekly_hearts", 0)
                            put("remaining_weekly_hearts", 3)
                            put("lifetime_purchased_hearts", 1)
                            put("lifetime_purchased_hearts_consumed", 0)
                            put("available_purchased_hearts", 1)
                            put("total_available_hearts", 4)
                            put("last_reset_week_key", "2026-12-14")
                        })
                    }
                }
            }
        }
        server = srv
        srv.start()
        registerLoopbackServer(srv.port)

        // First attempt fails (503)
        val l1 = CountDownLatch(1)
        var ok1 = true
        CoinsMarketplaceManager.purchaseProductAsync(context, CoinsMarketplaceManager.PRODUCT_GYM_HEART_1) { ok, _, _ ->
            ok1 = ok
            l1.countDown()
        }
        assertTrue(l1.await(10, TimeUnit.SECONDS))
        assertFalse(ok1)
        val persistedKeyAfterFailure = CoinsMarketplaceManager.getPendingIdempotencyKey(context, CoinsMarketplaceManager.PRODUCT_GYM_HEART_1)
        assertNotNull("Pending idempotency key must stay persisted across transient errors", persistedKeyAfterFailure)

        // Second attempt succeeds and MUST send the exact same idempotency_key
        val l2 = CountDownLatch(1)
        var ok2 = false
        CoinsMarketplaceManager.purchaseProductAsync(context, CoinsMarketplaceManager.PRODUCT_GYM_HEART_1) { ok, _, _ ->
            ok2 = ok
            l2.countDown()
        }
        assertTrue(l2.await(10, TimeUnit.SECONDS))
        assertTrue(ok2)
        assertEquals(2, observedIdems.size)
        assertEquals(observedIdems[0], observedIdems[1])
        assertEquals(persistedKeyAfterFailure, observedIdems[1])
        assertNull(CoinsMarketplaceManager.getPendingIdempotencyKey(context, CoinsMarketplaceManager.PRODUCT_GYM_HEART_1))
    }

    @Test
    fun insufficientCoinsAndDoubleTap_blockWithoutFakeSuccess() {
        val requestGate = CountDownLatch(1)
        val requestStarted = CountDownLatch(1)
        val serverHits = AtomicInteger(0)

        val srv = LoopbackHttpServer { _, _, _ ->
            serverHits.incrementAndGet()
            requestStarted.countDown()
            requestGate.await(5, TimeUnit.SECONDS)
            400 to JSONObject().apply {
                put("success", false)
                put("code", "INSUFFICIENT_COINS")
                put("error", "Requires 3 Coins; only 1 Coins available.")
            }
        }
        server = srv
        srv.start()
        registerLoopbackServer(srv.port)

        val l1 = CountDownLatch(1)
        val l2 = CountDownLatch(1)
        var ok1 = true
        var ok2 = true
        var msg2 = ""

        CoinsMarketplaceManager.purchaseProductAsync(context, CoinsMarketplaceManager.PRODUCT_GYM_HEART_1) { ok, _, _ ->
            ok1 = ok
            l1.countDown()
        }
        assertTrue(requestStarted.await(5, TimeUnit.SECONDS))

        // Concurrent double-tap while first purchase is in-flight
        CoinsMarketplaceManager.purchaseProductAsync(context, CoinsMarketplaceManager.PRODUCT_GYM_HEART_1) { ok, msg, _ ->
            ok2 = ok
            msg2 = msg
            l2.countDown()
        }
        assertTrue(l2.await(5, TimeUnit.SECONDS))
        assertFalse(ok2)
        assertTrue(msg2.contains("already in progress", ignoreCase = true))

        requestGate.countDown()
        assertTrue(l1.await(5, TimeUnit.SECONDS))
        assertFalse(ok1)
        assertEquals(1, serverHits.get())
        // Terminal rejection clears pending key and leaves inventory at default 3
        assertNull(CoinsMarketplaceManager.getPendingIdempotencyKey(context, CoinsMarketplaceManager.PRODUCT_GYM_HEART_1))
        assertEquals(3, db.getGymHeartInventory().totalAvailableHearts)
        assertTrue(CoinsMarketplaceManager.getReceiptHistory(context).isEmpty())
    }

    @Test
    fun localEngine_weeklyFirstDeductionMondayResetAndAdminResetPreservePurchasedHearts() {
        val tz = TimeZone.getTimeZone("Asia/Kolkata")
        val sundayNight = 1797186300000L // Sunday 13 Dec 2026 23:55 IST
        val mondayMorning = sundayNight + 10 * 60_000L // Monday 14 Dec 2026 00:05 IST

        db.applyAuthoritativeGymHeartInventory(
            weeklyIncludedHearts = 3,
            usedWeeklyHearts = 0,
            lifetimePurchasedHearts = 2,
            lifetimePurchasedHeartsConsumed = 0,
            lastResetWeekKey = "2026-12-07",
            serverTimeMs = sundayNight
        )
        assertEquals(5, db.getGymHeartInventory().totalAvailableHearts)
        assertEquals("♥ ♥ ♥ + 2 purchased (5 total)", GymModeRules.formatLivesBadge(5))

        // 3 weekly deductions + 1 purchased deduction (5 -> 4 -> 3 -> 2 -> 1)
        assertTrue(db.recordGymHeartDeduction("GYM-D1", null, "Missed 1", "DEDUCTED"))
        assertTrue(db.recordGymHeartDeduction("GYM-D2", null, "Missed 2", "DEDUCTED"))
        assertTrue(db.recordGymHeartDeduction("GYM-D3", null, "Missed 3", "DEDUCTED"))
        var midInv = db.getGymHeartInventory()
        assertEquals(0, midInv.remainingWeeklyHearts)
        assertEquals(2, midInv.availablePurchasedHearts)
        assertEquals(2, midInv.totalAvailableHearts)

        // 4th deduction consumes purchased heart
        assertTrue(db.recordGymHeartDeduction("GYM-D4", null, "Missed 4", "DEDUCTED"))
        midInv = db.getGymHeartInventory()
        assertEquals(0, midInv.remainingWeeklyHearts)
        assertEquals(1, midInv.availablePurchasedHearts)
        assertEquals(1, midInv.totalAvailableHearts)

        // Verify gym_heart_ledger recorded heart_source properly
        var weeklyRowCount = 0
        var purchasedRowCount = 0
        db.readableDatabase.rawQuery("SELECT heart_source FROM gym_heart_ledger WHERE event_type = 'HEART_CONSUMED'", null).use { c ->
            while (c.moveToNext()) {
                when (c.getString(0)) {
                    "WEEKLY_INCLUDED" -> weeklyRowCount++
                    "PURCHASED" -> purchasedRowCount++
                }
            }
        }
        assertEquals(3, weeklyRowCount)
        assertEquals(1, purchasedRowCount)

        // Monday 00:00 reset restores 3 weekly while preserving 1 remaining purchased -> 4 total
        val afterMonday = db.reconcileGymWeeklyResetPreservingPurchased(mondayMorning, tz)
        assertEquals("2026-12-14", afterMonday.lastResetWeekKey)
        assertEquals(3, afterMonday.remainingWeeklyHearts)
        assertEquals(1, afterMonday.availablePurchasedHearts)
        assertEquals(4, afterMonday.totalAvailableHearts)

        // Use 1 weekly heart, then run Admin Reset -> restores weekly 3 and preserves 1 purchased -> 4 total
        assertTrue(db.recordGymHeartDeduction("GYM-D5", null, "Missed 5", "DEDUCTED"))
        assertEquals(3, db.getGymHeartInventory().totalAvailableHearts)
        assertTrue(db.adminResetGymHearts("Admin recovery", "admin"))
        val afterAdmin = db.getGymHeartInventory()
        assertEquals(3, afterAdmin.remainingWeeklyHearts)
        assertEquals(1, afterAdmin.availablePurchasedHearts)
        assertEquals(4, afterAdmin.totalAvailableHearts)
    }

    @Test
    fun rewardsDashboardState_classifiesGymHeartWithoutThreeHeartClamp() {
        val overview = buildOverviewPayload(
            availableCoins = 4,
            weeklyIncluded = 3,
            usedWeekly = 1,
            lifetimePurchased = 2,
            lifetimeConsumed = 0
        )
        val wallet = CoinsMarketplaceManager.CoinWallet.fromJson(overview.getJSONObject("wallet"))
        val products = RewardsDashboardState.extractMarketplaceProducts(overview, wallet, isOffline = false)
        assertEquals(1, products.size)
        val heartProd = products[0]
        assertEquals(RewardsDashboardState.ProductKind.GYM_HEART, heartProd.kind)
        assertEquals("+1 Purchased Heart", heartProd.durationLabel)
        assertEquals(0, heartProd.durationMinutes)
        assertTrue(heartProd.canPurchase)

        val timing = GymModeRules.calculateTiming("18:00", "2026-12-17", "Asia/Kolkata")
        val gymState = RewardsDashboardState.buildGymModeState(
            nowMs = timing.activationAvailableMs + 60_000L,
            timing = timing,
            isPlannedToday = true,
            planReason = "",
            activeSession = null,
            isMusicActive = false,
            isAlreadyUsedToday = false,
            heartsRemaining = 5,
            livesRemaining = 5,
            syncStatus = "SYNCED",
            nextResetLabel = "Mon, Dec 21",
            weeklyFreeHearts = 3,
            availablePurchasedHearts = 2
        )
        assertEquals(5, gymState.heartsRemaining)
        assertEquals(3, gymState.weeklyFreeHearts)
        assertEquals(2, gymState.availablePurchasedHearts)
        assertEquals(5, gymState.totalAvailableHearts)
        assertTrue(gymState.heartsSummaryText.contains("3/3 weekly free + 2 purchased (5 total)"))
    }
}
