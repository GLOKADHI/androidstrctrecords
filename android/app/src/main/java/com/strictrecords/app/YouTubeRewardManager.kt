@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.regex.Pattern

/**
 * Authoritative Centralized YouTube Reward, Alternate-Day Access & Tampering Defense Manager.
 * Implements Part B:
 * - Scheduled alternate-day access (9:30 PM IST, every 2 calendar days from persisted anchor)
 * - Normal points-based access (Score >= 80)
 * - 72h / 168h / 720h anti-tampering penalty enforcement
 * - Complete claim workflow with Windows EXE and browser extension reconciliation
 * - Picture-in-Picture (PiP) authorization when reward is active
 */
object YouTubeRewardManager {

    private const val TAG = "YouTubeRewardManager"
    const val HARD_MAX_ALLOWANCE_SECONDS = 1200 // 20 minutes
    const val ANDROID_PLATFORM_DISCLOSURE = "YouTube only · Up to 20 minutes from activation, as authorized by the backend. Synchronized across your registered PC and browsers. Picture-in-Picture is permitted while active. Android OS does not permit terminating other apps; StrictRoutines enforces access through its enabled Accessibility service and overlay."

    private val VIDEO_ID_REGEX = Pattern.compile("^[A-Za-z0-9_-]{11}$")
    private val YOUTUBE_HOSTS = setOf("youtube.com", "www.youtube.com", "m.youtube.com", "youtu.be", "youtube-nocookie.com", "www.youtube-nocookie.com")

    private val worker by lazy { Executors.newSingleThreadExecutor { r -> Thread(r, "YouTubeReward-Worker").apply { isDaemon = true } } }
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val busy = AtomicBoolean(false)
    private val lease = YouTubeRewardLease()

    enum class PolicySyncState {
        POLICY_SYNCING,
        POLICY_VERIFIED,
        POLICY_STALE,
        POLICY_UNAVAILABLE,
        ELIGIBILITY_UNKNOWN
    }

    @Volatile var currentPolicyState: PolicySyncState = PolicySyncState.ELIGIBILITY_UNKNOWN
    @Volatile var cachedPolicy: AuthoritativeYouTubePolicy? = null
    @Volatile private var activeEntitlementExpiryMs: Long = 0L
    @Volatile private var lastAttempt = -30_000L
    @Volatile private var wasActive = false
    @Volatile private var boundaryAt = -10_000L
    private var expiryTask: Runnable? = null

    data class ScheduledAccessInfo(
        val anchorDate: String,
        val nextEligibleDate: String,
        val unlockTime: String,
        val isScheduledDay: Boolean,
        val isUnlockedNow: Boolean,
        val canClaimScheduled: Boolean,
        val claimedToday: Boolean,
        val lastClaimedDate: String,
        val secondsUntilNextUnlock: Int
    )

    data class PointsAccessInfo(
        val currentScore: Int,
        val requiredScore: Int,
        val remainingPointsNeeded: Int,
        val scoreEligible: Boolean,
        val canClaimPoints: Boolean
    )

    data class TamperingPenaltiesInfo(
        val effectiveLockActive: Boolean,
        val effectiveLockReason: String,
        val effectiveLockRemainingSeconds: Int,
        val extensionLockActive: Boolean,
        val uncleanExitLockActive: Boolean,
        val recoverySunday: String
    )

    data class ExtensionIntegrityInfo(
        val status: String,
        val browser: String,
        val connected: Boolean
    )

    data class ActiveEntitlementInfo(
        val entitlementId: String,
        val rewardSource: String,
        val activationTimestamp: String,
        val expiryTimestamp: String,
        val durationSeconds: Int,
        val remainingSeconds: Int
    )

    data class AuthoritativeYouTubePolicy(
        val success: Boolean,
        val decision: String, // ALLOW or BLOCK
        val allowed: Boolean,
        val reason: String,
        val scheduledAccess: ScheduledAccessInfo,
        val pointsAccess: PointsAccessInfo,
        val tamperingPenalties: TamperingPenaltiesInfo,
        val extensionIntegrity: ExtensionIntegrityInfo,
        val activeEntitlement: ActiveEntitlementInfo?
    )

    data class YouTubeReward(
        val rewardId: String,
        val accountId: String,
        val hourlyOccurrenceId: String,
        val submissionId: String,
        val validatedScore: Int,
        val isTimely: Boolean = true,
        val state: String,
        val selectedVideoId: String? = null,
        val allowedSeconds: Int = 1200,
        val expiryTime: String? = null,
        val activeClientId: String? = null,
        val remainingSeconds: Int = 0
    ) {
        val isAvailable get() = state == "AVAILABLE"
        val isActive get() = state == "ACTIVE"
        val isConsumed get() = state in setOf("CONSUMED", "EXPIRED", "CANCELLED")
    }

    data class RewardStatusResponse(
        val success: Boolean,
        val activeSession: YouTubeReward?,
        val availableRewards: List<YouTubeReward>,
        val totalAvailable: Int,
        val error: String? = null
    )

    fun parseRewardJson(json: JSONObject): YouTubeReward {
        return YouTubeReward(
            rewardId = json.optString("reward_id"),
            accountId = json.optString("account_id"),
            hourlyOccurrenceId = json.optString("hourly_occurrence_id"),
            submissionId = json.optString("submission_id"),
            validatedScore = json.optInt("validated_score", 0),
            isTimely = json.optBoolean("is_timely", true),
            state = json.optString("state", "AVAILABLE"),
            selectedVideoId = json.optString("selected_video_id").takeIf { it.isNotBlank() },
            allowedSeconds = json.optInt("allowed_seconds", 1200),
            expiryTime = json.optString("expiry_time").takeIf { it.isNotBlank() },
            activeClientId = json.optString("active_client_id").takeIf { it.isNotBlank() },
            remainingSeconds = json.optInt("remaining_seconds", 0)
        )
    }

    fun extractCanonicalVideoId(urlOrId: String?): String? {
        if (urlOrId.isNullOrBlank()) return null
        val clean = urlOrId.trim()
        if (VIDEO_ID_REGEX.matcher(clean).matches()) return clean

        return try {
            val uri = java.net.URI(clean)
            val host = uri.host?.lowercase(Locale.ROOT) ?: return null
            if (host !in YOUTUBE_HOSTS) return null

            if (host == "youtu.be") {
                val path = uri.path?.trimStart('/') ?: return null
                val candidate = path.split('/', '?', '#').firstOrNull() ?: ""
                return if (VIDEO_ID_REGEX.matcher(candidate).matches()) candidate else null
            }

            val query = uri.query
            if (!query.isNullOrBlank()) {
                val params = query.split('&')
                for (p in params) {
                    val parts = p.split('=', limit = 2)
                    if (parts.size == 2 && parts[0] == "v") {
                        val v = parts[1]
                        if (VIDEO_ID_REGEX.matcher(v).matches()) return v
                    }
                }
            }

            val path = uri.path ?: ""
            val segments = path.split('/').filter { it.isNotBlank() }
            if (segments.size >= 2 && segments[0] in setOf("embed", "v", "shorts")) {
                val candidate = segments[1]
                if (VIDEO_ID_REGEX.matcher(candidate).matches()) return candidate
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    fun calculateViewingAllowance(durationSeconds: Int?): Int = HARD_MAX_ALLOWANCE_SECONDS

    fun isSubmissionTimely(acceptedAtIso: String?, scheduledTimeIso: String?): Boolean = runCatching {
        parseIso(acceptedAtIso!!) <= parseIso(scheduledTimeIso!!) - 600_000L
    }.getOrDefault(false)

    fun parseIso(value: String): Long {
        val clean = value.trim().replace(' ', 'T')
        for (pattern in listOf("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", "yyyy-MM-dd'T'HH:mm:ssXXX", "yyyy-MM-dd'T'HH:mm:ss")) {
            val format = SimpleDateFormat(pattern, Locale.US).apply {
                isLenient = false
                timeZone = TimeZone.getTimeZone("Asia/Kolkata")
            }
            val position = java.text.ParsePosition(0)
            val date = format.parse(clean, position)
            if (date != null && position.index == clean.length) return date.time
        }
        return System.currentTimeMillis()
    }

    fun expiryDisplay(iso: String?): String = runCatching {
        if (iso.isNullOrBlank()) return "Unconfirmed"
        SimpleDateFormat("h:mm:ss a 'IST'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("Asia/Kolkata")
        }.format(Date(parseIso(iso)))
    }.getOrDefault("Unconfirmed")

    /**
     * Checks if a YouTube Reward is currently active on this device.
     */
    fun isYouTubeActive(context: Context?): Boolean {
        val now = System.currentTimeMillis()
        val active = activeEntitlementExpiryMs > now
        if (!active && wasActive && context != null) {
            changed(context, false)
        }
        return active
    }

    /**
     * Returns remaining seconds for active YouTube reward.
     */
    fun remainingSeconds(context: Context?): Int {
        val now = System.currentTimeMillis()
        if (activeEntitlementExpiryMs <= now) return 0
        return ((activeEntitlementExpiryMs - now) / 1000L).toInt().coerceAtLeast(0)
    }

    internal fun historyFreeBoundary(): Boolean = SystemClock.elapsedRealtime() - boundaryAt in 0..2000L

    private fun changed(context: Context, active: Boolean) {
        wasActive = active
        boundaryAt = SystemClock.elapsedRealtime()
        main.post {
            BackgroundMusicRestrictionManager.onRestrictionStateChanged(
                context,
                if (active) "youtube_reward_activated" else "youtube_reward_expired"
            )
            val service = StrictAccessibilityService.activeInstance
            val pkg = service?.confirmedForegroundTargetPackage()
            if (pkg != null && TargetAppMonitoringPolicy.targetForPackage(pkg)?.id == "youtube") {
                UsageAccessMonitor.onScreenUnavailable()
                StrictBotOverlayController.prepareDemoAccessRecheck(context)
                service.onYouTubeRewardChanged()
            }
        }
    }

    /**
     * Fetches the authoritative YouTube Policy from backend `/api/youtube/reward_policy`.
     */
    fun fetchPolicy(context: Context, callback: (Result<AuthoritativeYouTubePolicy>) -> Unit) {
        val app = context.applicationContext
        currentPolicyState = PolicySyncState.POLICY_SYNCING
        worker.execute {
            val endpoints = TaufaPcBridge.getCandidateEndpoints(app)
            for (ep in endpoints) {
                try {
                    val url = "$ep/api/youtube/reward_policy?account_id=user_lok"
                    val resp = getJson(url, 6_000)
                    if (resp != null && resp.optBoolean("success", false)) {
                        TaufaPcBridge.lastWorkingEndpoint = ep
                        val policy = parsePolicyJson(resp)
                        cachedPolicy = policy
                        currentPolicyState = PolicySyncState.POLICY_VERIFIED

                        // Check active entitlement and sync lease
                        val ent = policy.activeEntitlement
                        if (ent != null && ent.remainingSeconds > 0) {
                            val expMs = parseIso(ent.expiryTimestamp)
                            activeEntitlementExpiryMs = expMs
                            if (!wasActive) changed(app, true)
                        } else if (wasActive) {
                            activeEntitlementExpiryMs = 0L
                            changed(app, false)
                        }

                        main.post { callback(Result.success(policy)) }
                        return@execute
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to fetch policy from $ep: ${e.message}")
                }
            }
            currentPolicyState = if (cachedPolicy != null) PolicySyncState.POLICY_STALE else PolicySyncState.POLICY_UNAVAILABLE
            main.post { callback(Result.failure(IllegalStateException("Backend YouTube policy service unreachable"))) }
        }
    }

    /**
     * Claims scheduled alternate-day YouTube reward (at 9:30 PM IST).
     */
    fun claimScheduledReward(context: Context, callback: (Result<JSONObject>) -> Unit) {
        claimScheduledReward(context, java.util.UUID.randomUUID().toString(), callback)
    }

    fun claimScheduledReward(context: Context, claimRequestId: String, callback: (Result<JSONObject>) -> Unit) {
        val app = context.applicationContext
        worker.execute {
            val endpoints = TaufaPcBridge.getCandidateEndpoints(app)
            val payload = JSONObject().apply {
                put("account_id", "user_lok")
                put("client_id", "ANDROID_APK")
                put("claim_request_id", claimRequestId)
                put("claim_timestamp", SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("Asia/Kolkata")
                }.format(Date()))
            }

            for (ep in endpoints) {
                try {
                    val resp = postJson("$ep/api/youtube/scheduled_reward/claim", payload, 8_000)
                    if (resp != null) {
                        if (resp.optBoolean("success", false)) {
                            TaufaPcBridge.lastWorkingEndpoint = ep
                            val ent = resp.optJSONObject("entitlement")
                            val expStr = ent?.optString("expiry_timestamp") ?: ""
                            val expMs = parseIso(expStr).takeIf { it > System.currentTimeMillis() }
                                ?: (System.currentTimeMillis() + 1200_000L)

                            activeEntitlementExpiryMs = expMs
                            changed(app, true)

                            main.post { callback(Result.success(resp)) }
                            return@execute
                        } else {
                            val err = resp.optString("error", "Claim rejected by server")
                            main.post { callback(Result.failure(IllegalStateException(err))) }
                            return@execute
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Scheduled claim attempt error at $ep: ${e.message}")
                }
            }
            main.post { callback(Result.failure(IllegalStateException("Failed to connect to backend for reward claim"))) }
        }
    }

    /**
     * Claims points-based YouTube reward (Score >= 80).
     */
    fun claimPointsReward(context: Context, callback: (Result<JSONObject>) -> Unit) {
        claimPointsReward(context, java.util.UUID.randomUUID().toString(), callback)
    }

    fun claimPointsReward(context: Context, claimRequestId: String, callback: (Result<JSONObject>) -> Unit) {
        val app = context.applicationContext
        worker.execute {
            val endpoints = TaufaPcBridge.getCandidateEndpoints(app)
            val payload = JSONObject().apply {
                put("account_id", "user_lok")
                put("client_id", "ANDROID_APK")
                put("claim_request_id", claimRequestId)
                put("claim_timestamp", SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("Asia/Kolkata")
                }.format(Date()))
            }

            for (ep in endpoints) {
                try {
                    val resp = postJson("$ep/api/youtube/points_reward/claim", payload, 8_000)
                    if (resp != null) {
                        if (resp.optBoolean("success", false)) {
                            TaufaPcBridge.lastWorkingEndpoint = ep
                            val ent = resp.optJSONObject("entitlement")
                            val expStr = ent?.optString("expiry_timestamp") ?: ""
                            val expMs = parseIso(expStr).takeIf { it > System.currentTimeMillis() }
                                ?: (System.currentTimeMillis() + 1200_000L)

                            activeEntitlementExpiryMs = expMs
                            changed(app, true)

                            main.post { callback(Result.success(resp)) }
                            return@execute
                        } else {
                            val err = resp.optString("error", "Points claim rejected by server")
                            main.post { callback(Result.failure(IllegalStateException(err))) }
                            return@execute
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Points claim attempt error at $ep: ${e.message}")
                }
            }
            main.post { callback(Result.failure(IllegalStateException("Failed to connect to backend for points claim"))) }
        }
    }

    private fun parsePolicyJson(obj: JSONObject): AuthoritativeYouTubePolicy {
        val schedObj = obj.optJSONObject("scheduled_access") ?: JSONObject()
        val ptsObj = obj.optJSONObject("points_access") ?: JSONObject()
        val tampObj = obj.optJSONObject("tampering_penalties") ?: JSONObject()
        val extObj = obj.optJSONObject("extension_integrity") ?: JSONObject()
        val entObj = obj.optJSONObject("active_entitlement")

        val scheduled = ScheduledAccessInfo(
            anchorDate = schedObj.optString("anchor_date", ""),
            nextEligibleDate = schedObj.optString("next_eligible_date", ""),
            unlockTime = schedObj.optString("unlock_time", "21:30 (9:30 PM IST)"),
            isScheduledDay = schedObj.optBoolean("is_scheduled_day", false),
            isUnlockedNow = schedObj.optBoolean("is_unlocked_now", false),
            canClaimScheduled = schedObj.optBoolean("can_claim_scheduled", false),
            claimedToday = schedObj.optBoolean("claimed_today", false),
            lastClaimedDate = schedObj.optString("last_claimed_date", ""),
            secondsUntilNextUnlock = schedObj.optInt("seconds_until_next_unlock", 0)
        )

        val points = PointsAccessInfo(
            currentScore = ptsObj.optInt("current_score", 0),
            requiredScore = ptsObj.optInt("required_score", 80),
            remainingPointsNeeded = ptsObj.optInt("remaining_points_needed", 0),
            scoreEligible = ptsObj.optBoolean("score_eligible", false),
            canClaimPoints = ptsObj.optBoolean("can_claim_points", false)
        )

        val tampering = TamperingPenaltiesInfo(
            effectiveLockActive = tampObj.optBoolean("effective_lock_active", false),
            effectiveLockReason = tampObj.optString("effective_lock_reason", ""),
            effectiveLockRemainingSeconds = tampObj.optInt("effective_lock_remaining_seconds", 0),
            extensionLockActive = tampObj.optBoolean("extension_lock_active", false),
            uncleanExitLockActive = tampObj.optBoolean("unclean_exit_lock_active", false),
            recoverySunday = tampObj.optString("recovery_sunday", "")
        )

        val extension = ExtensionIntegrityInfo(
            status = extObj.optString("status", "EXTENSION_ENABLED"),
            browser = extObj.optString("browser", "brave"),
            connected = extObj.optBoolean("connected", true)
        )

        val activeEnt = if (entObj != null && entObj.optString("entitlement_id").isNotBlank()) {
            val exp = entObj.optString("expiry_timestamp", "")
            val remSec = maxOf(0, ((parseIso(exp) - System.currentTimeMillis()) / 1000L).toInt())
            ActiveEntitlementInfo(
                entitlementId = entObj.optString("entitlement_id"),
                rewardSource = entObj.optString("reward_source", "SCHEDULED"),
                activationTimestamp = entObj.optString("activation_timestamp", ""),
                expiryTimestamp = exp,
                durationSeconds = entObj.optInt("duration_seconds", 1200),
                remainingSeconds = remSec
            )
        } else null

        return AuthoritativeYouTubePolicy(
            success = obj.optBoolean("success", true),
            decision = obj.optString("decision", "BLOCK"),
            allowed = obj.optBoolean("allowed", false),
            reason = obj.optString("reason", ""),
            scheduledAccess = scheduled,
            pointsAccess = points,
            tamperingPenalties = tampering,
            extensionIntegrity = extension,
            activeEntitlement = activeEnt
        )
    }

    private fun getJson(urlStr: String, timeoutMs: Int): JSONObject? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                doInput = true
                setRequestProperty("Accept", "application/json")
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (text.isNotBlank()) JSONObject(text) else null
        } catch (_: Exception) {
            null
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    private fun postJson(urlStr: String, payload: JSONObject, timeoutMs: Int): JSONObject? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                doInput = true
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(payload.toString())
                writer.flush()
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (text.isNotBlank()) JSONObject(text) else null
        } catch (_: Exception) {
            null
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    // Compatibility method for legacy caller
    fun fetchRewardStatus(db: StrictRecordsLocalDb, serverEndpoint: String, accountId: String, callback: (Result<RewardStatusResponse>) -> Unit) {
        fetchPolicy(db.appContextForRewards()) { res ->
            res.onSuccess { p ->
                val active = p.activeEntitlement?.let { ent ->
                    YouTubeReward(
                        rewardId = ent.entitlementId,
                        accountId = accountId,
                        hourlyOccurrenceId = "",
                        submissionId = "",
                        validatedScore = 8,
                        state = "ACTIVE",
                        expiryTime = ent.expiryTimestamp,
                        remainingSeconds = ent.remainingSeconds
                    )
                }
                callback(Result.success(RewardStatusResponse(true, active, emptyList(), 0)))
            }.onFailure {
                callback(Result.failure(it))
            }
        }
    }

    fun startSession(db: StrictRecordsLocalDb, serverEndpoint: String, rewardId: String, clientId: String = "ANDROID", callback: (Result<JSONObject>) -> Unit) {
        claimScheduledReward(db.appContextForRewards(), callback)
    }

    fun captureRemoteReview(db: StrictRecordsLocalDb, result: JSONObject) {
        // Compatibility handler for remote review receipts
    }

    fun captureAcceptance(db: StrictRecordsLocalDb, submission: String, activity: String, accepted: String) {
        // Compatibility handler for hourly reward acceptances
    }

    fun tick(context: Context) {
        isYouTubeActive(context)
    }
}
