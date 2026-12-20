@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Part A (Sections 1–6): Persistent AI Service Health Monitoring & Provider Failover Manager.
 *
 * - Replaces repeated on-window-open "Taufa AI Service Unavailable" requests with a single
 *   persistent AI service health record and a 60-minute (3,600,000 ms) periodic check.
 * - Never issues a new AI test request when opening the dashboard, scheduling window,
 *   proof-submission window, activity screen, switching tabs, or returning from background
 *   unless the cached record is older than 60 minutes or manually retried in Settings.
 * - Coordinates primary provider (Taufa AI) and fallback provider (Official OpenAI API)
 *   via the backend health coordinator (`/api/ai_health/status` and `/api/ai_health/check`).
 */
object AiServiceHealthManager {
    private const val TAG = "AiServiceHealth"
    const val PREFS_NAME = "strictrecords_ai_health_v1"
    const val KEY_HEALTH_RECORD = "ai_service_health_record_json"
    const val HEALTH_CHECK_INTERVAL_MS = 60L * 60L * 1000L // 60 minutes (3,600,000 ms)
    const val JOB_ID_PERIODIC_HEALTH = 94101

    // Standardized UI status labels (Part A, Section 4)
    const val UI_STATUS_CHECKING = "AI STATUS: CHECKING"
    const val UI_STATUS_CONNECTED_TAUFA = "AI STATUS: CONNECTED – TAUFA AI"
    const val UI_STATUS_CONNECTED_OPENAI = "AI STATUS: CONNECTED – OPENAI FALLBACK"
    const val UI_STATUS_CONNECTED_LOCAL = "AI STATUS: CONNECTED – LOCAL MODEL FALLBACK"
    const val UI_STATUS_READY_OFFLINE = "AI STATUS: READY – OFFLINE GEMMA"
    const val UI_STATUS_DEGRADED = "AI STATUS: DEGRADED"
    const val UI_STATUS_UNAVAILABLE = "AI STATUS: UNAVAILABLE"
    const val UI_STATUS_OUTDATED = "AI STATUS: LAST CHECK OUTDATED"

    data class OpenAiProfileSafe(
        val profileId: String = "",
        val name: String = "",
        val priority: Int = 1,
        val model: String = "gpt-4o-mini",
        val enabled: Boolean = true,
        val isConfigured: Boolean = false,
        val status: String = "NOT_CONFIGURED",
        val lastChecked: String = "",
        val lastError: String = "",
        val latencyMs: Int = 0
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("profile_id", profileId)
            put("name", name)
            put("priority", priority)
            put("model", model)
            put("enabled", enabled)
            put("is_configured", isConfigured)
            put("status", status)
            put("last_checked", lastChecked)
            put("last_error", lastError)
            put("response_latency_ms", latencyMs)
        }

        companion object {
            fun fromJson(json: JSONObject): OpenAiProfileSafe {
                return OpenAiProfileSafe(
                    profileId = json.optString("profile_id", ""),
                    name = json.optString("name", ""),
                    priority = json.optInt("priority", 1),
                    model = json.optString("model", "gpt-4o-mini"),
                    enabled = json.optBoolean("enabled", true),
                    isConfigured = json.optBoolean("is_configured", false),
                    status = json.optString("status", "NOT_CONFIGURED").uppercase(Locale.US),
                    lastChecked = json.optString("last_checked", ""),
                    lastError = json.optString("last_error", ""),
                    latencyMs = json.optInt("response_latency_ms", 0)
                )
            }
        }
    }

    data class HealthRecord(
        val lastHealthCheck: String = "",
        val lastHealthCheckMs: Long = 0L,
        val nextHealthCheck: String = "",
        val nextHealthCheckMs: Long = 0L,
        val taufaStatus: String = "NOT_CHECKED",
        val openaiStatus: String = "NOT_CHECKED",
        val activeProvider: String = "UNAVAILABLE", // TAUFA_AI | OPENAI_FALLBACK | UNAVAILABLE
        val lastSuccessfulProvider: String = "",
        val responseLatencyMs: Int = 0,
        val lastError: String = "",
        val healthCheckRequestId: String = "",
        val uiStatus: String = UI_STATUS_OUTDATED,
        val isChecking: Boolean = false,
        val configVersion: Int = 1,
        val profiles: List<OpenAiProfileSafe> = emptyList(),
        val lastSyncTimestamp: String = "",
        val onDeviceStatus: String = "UNVERIFIED",
        val onDeviceVerifiedAtMs: Long = 0L
    ) {
        private val remoteAvailable: Boolean
            get() = when (activeProvider) {
                "TAUFA_AI" -> taufaStatus == "CONNECTED"
                "OPENAI_FALLBACK" -> openaiStatus == "CONNECTED"
                "LM_STUDIO_FALLBACK", "OLLAMA_FALLBACK" -> lastHealthCheckMs > 0L
                else -> false
            }
        val isAvailable: Boolean
            get() = remoteAvailable || (activeProvider == LocalAiFallbackPolicy.PROVIDER &&
                onDeviceStatus == "VERIFIED" && onDeviceVerifiedAtMs > 0L)

        /** PC/config responses describe remote providers, not this phone's native runtime. */
        fun withOnDeviceRuntime(status: String, verifiedAtMs: Long): HealthRecord {
            val verified = status == "VERIFIED" && verifiedAtMs > 0L
            val active = when {
                remoteAvailable -> activeProvider
                verified -> LocalAiFallbackPolicy.PROVIDER
                activeProvider in setOf(LocalAiFallbackPolicy.PROVIDER, "TAUFA_AI", "OPENAI_FALLBACK", "LM_STUDIO_FALLBACK", "OLLAMA_FALLBACK") -> "UNAVAILABLE"
                else -> activeProvider
            }
            return copy(activeProvider = active, onDeviceStatus = status,
                onDeviceVerifiedAtMs = if (verified) verifiedAtMs else 0L,
                uiStatus = if (active == LocalAiFallbackPolicy.PROVIDER) UI_STATUS_READY_OFFLINE else uiStatus)
        }

        fun isStale(nowMs: Long = System.currentTimeMillis()): Boolean {
            if (lastHealthCheckMs <= 0L) return true
            return (nowMs - lastHealthCheckMs) >= HEALTH_CHECK_INTERVAL_MS
        }

        fun effectiveUiStatus(nowMs: Long = System.currentTimeMillis()): String {
            if (isChecking && !isAvailable) return UI_STATUS_CHECKING
            if (activeProvider == LocalAiFallbackPolicy.PROVIDER && onDeviceStatus == "VERIFIED") return UI_STATUS_READY_OFFLINE
            if (lastHealthCheckMs <= 0L) return UI_STATUS_OUTDATED
            return when {
                activeProvider == "TAUFA_AI" && remoteAvailable -> UI_STATUS_CONNECTED_TAUFA
                activeProvider == "OPENAI_FALLBACK" && remoteAvailable -> UI_STATUS_CONNECTED_OPENAI
                activeProvider in setOf("LM_STUDIO_FALLBACK", "OLLAMA_FALLBACK") && remoteAvailable -> UI_STATUS_CONNECTED_LOCAL
                taufaStatus == "DEGRADED" || openaiStatus == "DEGRADED" -> UI_STATUS_DEGRADED
                isStale(nowMs) && !isAvailable -> UI_STATUS_OUTDATED
                else -> UI_STATUS_UNAVAILABLE
            }
        }

        fun toJson(): JSONObject = JSONObject().apply {
            put("last_health_check", lastHealthCheck)
            put("last_health_check_ms", lastHealthCheckMs)
            put("next_health_check", nextHealthCheck)
            put("next_health_check_ms", nextHealthCheckMs)
            put("taufa_status", taufaStatus)
            put("openai_status", openaiStatus)
            put("active_provider", activeProvider)
            put("last_successful_provider", lastSuccessfulProvider)
            put("response_latency", responseLatencyMs)
            put("last_error", lastError)
            put("health_check_request_id", healthCheckRequestId)
            put("ui_status", uiStatus)
            put("is_checking", isChecking)
            put("config_version", configVersion)
            put("last_sync_timestamp", lastSyncTimestamp)
            put("on_device_status", onDeviceStatus)
            put("on_device_verified_at_ms", onDeviceVerifiedAtMs)
            val arr = JSONArray()
            for (p in profiles) arr.put(p.toJson())
            put("profiles", arr)
        }

        companion object {
            fun fromJson(json: JSONObject): HealthRecord {
                val active = json.optString("active_provider", "UNAVAILABLE").uppercase(Locale.US)
                val taufa = json.optString("taufa_status", "NOT_CHECKED").uppercase(Locale.US)
                val openai = json.optString("openai_status", "NOT_CHECKED").uppercase(Locale.US)
                val lastMs = json.optLong("last_health_check_ms", 0L)
                val nextMs = json.optLong("next_health_check_ms", if (lastMs > 0L) lastMs + HEALTH_CHECK_INTERVAL_MS else 0L)
                val ver = json.optInt("config_version", 1)
                val syncTs = json.optString("last_sync_timestamp", "")

                val profList = mutableListOf<OpenAiProfileSafe>()
                val arr = json.optJSONArray("profiles")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i)
                        if (obj != null) {
                            profList.add(OpenAiProfileSafe.fromJson(obj))
                        }
                    }
                }
                if (profList.isEmpty()) {
                    for (i in 1..5) {
                        profList.add(OpenAiProfileSafe(
                            profileId = "openai_$i",
                            name = "OpenAI API $i",
                            priority = i,
                            model = "gpt-4o-mini",
                            enabled = (i == 1),
                            status = if (i == 1 && openai == "CONNECTED") "CONNECTED" else "NOT_CONFIGURED"
                        ))
                    }
                }

                val ui = json.optString("ui_status", "").ifBlank {
                    when {
                        active == "TAUFA_AI" -> UI_STATUS_CONNECTED_TAUFA
                        active == "OPENAI_FALLBACK" -> UI_STATUS_CONNECTED_OPENAI
                        active in setOf("LM_STUDIO_FALLBACK", "OLLAMA_FALLBACK", "ON_DEVICE_GEMMA") -> UI_STATUS_CONNECTED_LOCAL
                        taufa == "DEGRADED" || openai == "DEGRADED" -> UI_STATUS_DEGRADED
                        lastMs <= 0L -> UI_STATUS_OUTDATED
                        else -> UI_STATUS_UNAVAILABLE
                    }
                }
                return HealthRecord(
                    lastHealthCheck = json.optString("last_health_check", formatIso(lastMs)),
                    lastHealthCheckMs = lastMs,
                    nextHealthCheck = json.optString("next_health_check", formatIso(nextMs)),
                    nextHealthCheckMs = nextMs,
                    taufaStatus = taufa,
                    openaiStatus = openai,
                    activeProvider = active,
                    lastSuccessfulProvider = json.optString("last_successful_provider", ""),
                    responseLatencyMs = json.optInt("response_latency", 0),
                    lastError = json.optString("last_error", ""),
                    healthCheckRequestId = json.optString("health_check_request_id", ""),
                    uiStatus = ui,
                    isChecking = json.optBoolean("is_checking", false),
                    configVersion = ver,
                    profiles = profList,
                    lastSyncTimestamp = syncTs,
                    onDeviceStatus = json.optString("on_device_status", "UNVERIFIED"),
                    onDeviceVerifiedAtMs = json.optLong("on_device_verified_at_ms", 0L)
                )
            }
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val checkInFlight = AtomicBoolean(false)
    private val configSyncInFlight = AtomicBoolean(false)
    private const val CONFIG_SYNC_COOLDOWN_MS = 60_000L
    @Volatile
    private var lastConfigSyncMs: Long = 0L
    private val pendingHealthCallbacks = CopyOnWriteArrayList<(HealthRecord) -> Unit>()
    private val pendingConfigCallbacks = CopyOnWriteArrayList<(HealthRecord) -> Unit>()
    private val listeners = CopyOnWriteArrayList<(HealthRecord) -> Unit>()

    @Volatile
    private var memoryCache: HealthRecord? = null

    fun addListener(listener: (HealthRecord) -> Unit) {
        if (!listeners.contains(listener)) {
            listeners.add(listener)
        }
    }

    fun removeListener(listener: (HealthRecord) -> Unit) {
        listeners.remove(listener)
    }

    private fun notifyListeners(record: HealthRecord) {
        mainHandler.post {
            for (l in listeners) {
                runCatching { l(record) }
            }
        }
    }

    fun formatIso(ms: Long): String {
        if (ms <= 0L) return ""
        return try {
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("Asia/Kolkata")
            }.format(Date(ms))
        } catch (_: Exception) {
            ""
        }
    }

    /**
     * Reads the persistent AI health record from local storage without making ANY network call.
     */
    fun getCachedHealthRecord(context: Context): HealthRecord {
        memoryCache?.let { return withLocalRuntime(context, it) }
        synchronized(this) {
            memoryCache?.let { return withLocalRuntime(context, it) }
            val app = context.applicationContext
            val prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            var raw = prefs.getString(KEY_HEALTH_RECORD, null)
            if (raw.isNullOrBlank()) {
                raw = runCatching {
                    StrictRecordsLocalDb.getInstance(app).getConfigValue(KEY_HEALTH_RECORD, "")
                }.getOrNull()
            }
            val loaded = if (!raw.isNullOrBlank()) {
                runCatching { HealthRecord.fromJson(JSONObject(raw)) }.getOrDefault(HealthRecord())
            } else {
                HealthRecord()
            }
            memoryCache = loaded
            return withLocalRuntime(app, loaded)
        }
    }

    private fun withLocalRuntime(context: Context, record: HealthRecord): HealthRecord {
        val verifiedAt = OnDeviceAiFallback.verifiedAt(context)
        val status = when {
            !OnDeviceModelStore.enabled(context) -> "DISABLED"
            verifiedAt > 0L -> "VERIFIED"
            OnDeviceAiFallback.runtimeFailed(context) -> "FAILED"
            OnDeviceModelStore.isReady(context) -> "UNVERIFIED"
            else -> "NOT_INSTALLED"
        }
        return record.withOnDeviceRuntime(status, verifiedAt)
    }

    /**
     * Persists the authoritative AI health record to SharedPreferences and SQLite.
     */
    fun saveHealthRecord(context: Context, record: HealthRecord) {
        val app = context.applicationContext
        val raw = record.toJson().toString()
        synchronized(this) {
            memoryCache = record
            app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_HEALTH_RECORD, raw)
                .apply()
            runCatching {
                StrictRecordsLocalDb.getInstance(app).setConfigValue(KEY_HEALTH_RECORD, raw)
            }
        }
        notifyListeners(withLocalRuntime(app, record))
    }

    /**
     * Schedules the single unique 60-minute periodic background job via Android JobScheduler.
     * Also performs an opportunistic refresh ONLY if the cached record is stale (> 60 minutes old).
     */
    fun initializeAndSchedulePeriodicCheck(context: Context) {
        val app = context.applicationContext
        try {
            val scheduler = app.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler
            val existingJob = scheduler?.allPendingJobs?.firstOrNull { it.id == JOB_ID_PERIODIC_HEALTH }
            if (existingJob == null) {
                val component = ComponentName(app, AiHealthCheckJobService::class.java)
                val jobInfo = JobInfo.Builder(JOB_ID_PERIODIC_HEALTH, component)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPeriodic(HEALTH_CHECK_INTERVAL_MS)
                    .setPersisted(true)
                    .build()
                scheduler?.schedule(jobInfo)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to schedule periodic AI health job: ${e.message}")
        }
        refreshIfStaleAsync(app, reason = "app_init_or_resume")
        synchronizeConfigWithBackend(app, force = false)
    }

    /**
     * Opportunistic check: runs a background health check ONLY if the persistent record
     * has never been checked or is older than 60 minutes (3,600,000 ms).
     */
    fun refreshIfStaleAsync(
        context: Context,
        reason: String = "opportunistic_stale_check",
        onComplete: ((HealthRecord) -> Unit)? = null
    ) {
        val current = getCachedHealthRecord(context)
        if (!current.isStale()) {
            onComplete?.let { cb -> mainHandler.post { cb(current) } }
            return
        }
        executeHealthCheckAsync(context, force = false, reason = reason, onComplete = onComplete)
    }

    /**
     * Manual "Retry AI Connection" action in Settings: forces an immediate real health check.
     */
    fun retryAiConnectionNow(context: Context, onComplete: ((HealthRecord) -> Unit)? = null) {
        executeHealthCheckAsync(context, force = true, reason = "manual_settings_retry", onComplete = onComplete)
    }

    fun executeHealthCheckAsync(
        context: Context,
        force: Boolean,
        reason: String,
        onComplete: ((HealthRecord) -> Unit)? = null
    ) {
        val app = context.applicationContext
        val cached = getCachedHealthRecord(app)
        if (!force && !cached.isStale()) {
            onComplete?.let { cb -> mainHandler.post { cb(cached) } }
            return
        }
        onComplete?.let { pendingHealthCallbacks.add(it) }
        if (!checkInFlight.compareAndSet(false, true)) {
            // Coalesced onto the active in-flight check so caller receives the real fresh result.
            return
        }

        val checkingState = cached.copy(isChecking = true, uiStatus = UI_STATUS_CHECKING)
        memoryCache = checkingState
        notifyListeners(checkingState)

        ResourceAwareTaskCoordinator.executeNetworkOrUpload(
            "ai_health_check",
            ResourceAwareTaskCoordinator.TaskPriority.P2_ESSENTIAL_DEFERRED
        ) {
            var completedRecord = cached
            try {
                completedRecord = performBlockingHealthCheck(app, force = force, reason = reason)
                saveHealthRecord(app, completedRecord)
            } finally {
                checkInFlight.set(false)
                val callbacks = ArrayList(pendingHealthCallbacks)
                pendingHealthCallbacks.clear()
                if (callbacks.isNotEmpty()) {
                    mainHandler.post {
                        for (cb in callbacks) {
                            runCatching { cb(completedRecord) }
                        }
                    }
                }
            }
        }
    }

    /**
     * Executes a single lightweight real health check against the paired backend coordinator
     * (`/api/ai_health/check`), which probes Taufa AI first and Official OpenAI API fallback second.
     */
    fun performBlockingHealthCheck(
        context: Context,
        force: Boolean = false,
        reason: String = "scheduled_60m"
    ): HealthRecord {
        val app = context.applicationContext
        val cached = getCachedHealthRecord(app)
        val nowMs = System.currentTimeMillis()
        if (!force && !cached.isStale(nowMs)) {
            return cached
        }

        val requestId = "ai_hc_${UUID.randomUUID().toString().replace("-", "").take(16)}"
        val startElapsed = System.currentTimeMillis()
        val db = StrictRecordsLocalDb.getInstance(app)
        val reg = db.getDeviceRegistration()
        val candidateEndpoints = TaufaPcBridge.getCandidateEndpoints(app)
        var lastError = "PC server unreachable"

        for (endpointBase in candidateEndpoints) {
            var conn: HttpURLConnection? = null
            try {
                val url = URL("${endpointBase.trimEnd('/')}/api/ai_health/check")
                conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 5_000
                    readTimeout = 10_000
                    doInput = true
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                    setRequestProperty("X-Device-Id", reg?.optString("device_id").orEmpty())
                    setRequestProperty("X-Device-Token", reg?.optString("device_token").orEmpty())
                }
                val reqBody = JSONObject().apply {
                    put("force", force)
                    put("reason", reason)
                    put("health_check_request_id", requestId)
                }
                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                    writer.write(reqBody.toString())
                    writer.flush()
                }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val bodyText = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
                val measuredLatency = (System.currentTimeMillis() - startElapsed).toInt().coerceAtLeast(1)

                if (code in 200..299 && bodyText.isNotBlank()) {
                    TaufaPcBridge.lastWorkingEndpoint = endpointBase
                    val json = JSONObject(bodyText)
                    val parsed = HealthRecord.fromJson(json)
                    val finalMs = if (parsed.lastHealthCheckMs > 0L) parsed.lastHealthCheckMs else System.currentTimeMillis()
                    return withLocalRuntime(app, parsed.copy(
                        lastHealthCheck = parsed.lastHealthCheck.ifBlank { formatIso(finalMs) },
                        lastHealthCheckMs = finalMs,
                        nextHealthCheck = parsed.nextHealthCheck.ifBlank { formatIso(finalMs + HEALTH_CHECK_INTERVAL_MS) },
                        nextHealthCheckMs = if (parsed.nextHealthCheckMs > 0L) parsed.nextHealthCheckMs else finalMs + HEALTH_CHECK_INTERVAL_MS,
                        responseLatencyMs = if (parsed.responseLatencyMs > 0) parsed.responseLatencyMs else measuredLatency,
                        healthCheckRequestId = parsed.healthCheckRequestId.ifBlank { requestId },
                        isChecking = false
                    ))
                } else {
                    lastError = "Backend AI health endpoint returned HTTP $code"
                }
            } catch (e: Exception) {
                lastError = "${e.javaClass.simpleName}: ${e.message}"
            } finally {
                runCatching { conn?.disconnect() }
            }
        }

        val completedMs = System.currentTimeMillis()
        val measuredLatency = (completedMs - startElapsed).toInt().coerceAtLeast(1)
        return withLocalRuntime(app, HealthRecord(
            lastHealthCheck = formatIso(completedMs),
            lastHealthCheckMs = completedMs,
            nextHealthCheck = formatIso(completedMs + HEALTH_CHECK_INTERVAL_MS),
            nextHealthCheckMs = completedMs + HEALTH_CHECK_INTERVAL_MS,
            taufaStatus = "UNAVAILABLE",
            openaiStatus = "UNAVAILABLE",
            activeProvider = "UNAVAILABLE",
            lastSuccessfulProvider = cached.lastSuccessfulProvider,
            responseLatencyMs = measuredLatency,
            lastError = lastError,
            healthCheckRequestId = requestId,
            uiStatus = UI_STATUS_UNAVAILABLE,
            isChecking = false
        ))
    }

    /**
     * Updates cached provider health after a live validation response arrives from the server.
     */
    fun recordLiveValidationOutcome(
        context: Context,
        provider: String,
        success: Boolean,
        latencyMs: Int = 0,
        errorReason: String = ""
    ) {
        val current = getCachedHealthRecord(context)
        val nowMs = System.currentTimeMillis()
        val normProvider = provider.uppercase(Locale.US)
        val updated = when {
            success && normProvider in setOf("LM_STUDIO_FALLBACK", "OLLAMA_FALLBACK", "ON_DEVICE_GEMMA") -> current.copy(
                lastHealthCheck = formatIso(nowMs), lastHealthCheckMs = nowMs,
                nextHealthCheck = formatIso(nowMs + HEALTH_CHECK_INTERVAL_MS),
                nextHealthCheckMs = nowMs + HEALTH_CHECK_INTERVAL_MS,
                activeProvider = normProvider, lastSuccessfulProvider = normProvider,
                responseLatencyMs = if (latencyMs > 0) latencyMs else current.responseLatencyMs,
                lastError = "", uiStatus = UI_STATUS_CONNECTED_LOCAL, isChecking = false
            )
            success && normProvider.contains("OPENAI") -> current.copy(
                lastHealthCheck = formatIso(nowMs),
                lastHealthCheckMs = nowMs,
                nextHealthCheck = formatIso(nowMs + HEALTH_CHECK_INTERVAL_MS),
                nextHealthCheckMs = nowMs + HEALTH_CHECK_INTERVAL_MS,
                openaiStatus = "CONNECTED",
                activeProvider = "OPENAI_FALLBACK",
                lastSuccessfulProvider = "OPENAI_FALLBACK",
                responseLatencyMs = if (latencyMs > 0) latencyMs else current.responseLatencyMs,
                lastError = "",
                uiStatus = UI_STATUS_CONNECTED_OPENAI,
                isChecking = false
            )
            success -> current.copy(
                lastHealthCheck = formatIso(nowMs),
                lastHealthCheckMs = nowMs,
                nextHealthCheck = formatIso(nowMs + HEALTH_CHECK_INTERVAL_MS),
                nextHealthCheckMs = nowMs + HEALTH_CHECK_INTERVAL_MS,
                taufaStatus = "CONNECTED",
                activeProvider = "TAUFA_AI",
                lastSuccessfulProvider = "TAUFA_AI",
                responseLatencyMs = if (latencyMs > 0) latencyMs else current.responseLatencyMs,
                lastError = "",
                uiStatus = UI_STATUS_CONNECTED_TAUFA,
                isChecking = false
            )
            normProvider == "UNAVAILABLE" -> current.copy(
                activeProvider = "UNAVAILABLE", taufaStatus = "UNAVAILABLE", openaiStatus = "UNAVAILABLE",
                lastError = errorReason.ifBlank { current.lastError }, isChecking = false
            )
            normProvider == "TAUFA_AI" -> current.copy(
                taufaStatus = "UNAVAILABLE",
                activeProvider = if (current.activeProvider == "TAUFA_AI") "UNAVAILABLE" else current.activeProvider,
                lastError = errorReason.ifBlank { current.lastError }, isChecking = false
            )
            else -> current.copy(
                lastError = errorReason.ifBlank { current.lastError },
                isChecking = false
            )
        }
        saveHealthRecord(context, updated)
    }

    /**
     * Synchronizes safe AI configuration metadata (Version, Priority, 5 Profiles) from backend.
     * Guaranteed ZERO API keys handled or received on Android.
     */
    fun synchronizeConfigWithBackend(
        context: Context,
        force: Boolean = false,
        onComplete: ((HealthRecord) -> Unit)? = null
    ) {
        val app = context.applicationContext
        val now = System.currentTimeMillis()
        if (!force && lastConfigSyncMs > 0L && (now - lastConfigSyncMs) < CONFIG_SYNC_COOLDOWN_MS) {
            onComplete?.let { cb -> mainHandler.post { cb(getCachedHealthRecord(app)) } }
            return
        }
        onComplete?.let { pendingConfigCallbacks.add(it) }
        if (!configSyncInFlight.compareAndSet(false, true)) {
            return
        }

        ResourceAwareTaskCoordinator.executeNetworkOrUpload(
            "ai_health_config_sync",
            ResourceAwareTaskCoordinator.TaskPriority.P2_ESSENTIAL_DEFERRED
        ) {
            var updated = getCachedHealthRecord(app)
            try {
                val db = StrictRecordsLocalDb.getInstance(app)
                val reg = db.getDeviceRegistration()
                val candidateEndpoints = TaufaPcBridge.getCandidateEndpoints(app)

                for (endpointBase in candidateEndpoints) {
                    var conn: HttpURLConnection? = null
                    try {
                        val url = URL("${endpointBase.trimEnd('/')}/api/ai/config")
                        conn = (url.openConnection() as HttpURLConnection).apply {
                            requestMethod = "GET"
                            connectTimeout = 4_000
                            readTimeout = 6_000
                            setRequestProperty("X-Device-Id", reg?.optString("device_id").orEmpty())
                            setRequestProperty("X-Device-Token", reg?.optString("device_token").orEmpty())
                        }
                        val code = conn.responseCode
                        if (code in 200..299) {
                            val bodyText = conn.inputStream.bufferedReader().use { it.readText() }
                            val json = JSONObject(bodyText)
                            if (json.optBoolean("success", true)) {
                                val serverVer = json.optInt("config_version", 1)
                                val arr = json.optJSONArray("profiles")
                                val profs = mutableListOf<OpenAiProfileSafe>()
                                if (arr != null) {
                                    for (i in 0 until arr.length()) {
                                        val obj = arr.optJSONObject(i)
                                        if (obj != null) profs.add(OpenAiProfileSafe.fromJson(obj))
                                    }
                                }
                                val nowIso = formatIso(System.currentTimeMillis())
                                updated = updated.copy(
                                    configVersion = serverVer,
                                    profiles = if (profs.isNotEmpty()) profs else updated.profiles,
                                    lastSyncTimestamp = nowIso
                                )
                                saveHealthRecord(app, updated)
                                lastConfigSyncMs = System.currentTimeMillis()
                                TaufaPcBridge.lastWorkingEndpoint = endpointBase
                                break
                            }
                        }
                    } catch (e: Exception) {
                        Log.d(TAG, "Config sync endpoint failed on $endpointBase: ${e.message}")
                    } finally {
                        runCatching { conn?.disconnect() }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "synchronizeConfigWithBackend failed: ${e.message}")
                updated = getCachedHealthRecord(app)
            } finally {
                configSyncInFlight.set(false)
                val callbacks = ArrayList(pendingConfigCallbacks)
                pendingConfigCallbacks.clear()
                if (callbacks.isNotEmpty()) {
                    mainHandler.post {
                        for (cb in callbacks) {
                            runCatching { cb(updated) }
                        }
                    }
                }
            }
        }
    }
}

/**
 * AI Services & Validation Status Card for Settings (Section 4).
 * Displays primary-provider health and this phone's verified offline runtime.
 */
object AiHealthSettingsCard {
    fun create(context: Context, onRefresh: () -> Unit): View {
        val p = EverydayTropicalTheme.palette(context)
        val density = context.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()

        val health = AiServiceHealthManager.getCachedHealthRecord(context)
        val uiStatus = health.effectiveUiStatus()
        val tone = when (uiStatus) {
            AiServiceHealthManager.UI_STATUS_CONNECTED_TAUFA,
            AiServiceHealthManager.UI_STATUS_CONNECTED_LOCAL,
            AiServiceHealthManager.UI_STATUS_READY_OFFLINE,
            AiServiceHealthManager.UI_STATUS_CONNECTED_OPENAI -> TropicalDesignComponents.BadgeTone.SUCCESS
            AiServiceHealthManager.UI_STATUS_CHECKING -> TropicalDesignComponents.BadgeTone.GOLD
            AiServiceHealthManager.UI_STATUS_DEGRADED,
            AiServiceHealthManager.UI_STATUS_OUTDATED -> TropicalDesignComponents.BadgeTone.WARNING
            else -> TropicalDesignComponents.BadgeTone.ERROR
        }

        val root = TropicalDesignComponents.standardCard(
            context = context,
            paddingDp = EverydayTropicalTheme.Spacing.CARD_PADDING_DP,
            cornerDp = EverydayTropicalTheme.Spacing.CORNER_CARD_DP,
            accentGoldBorder = tone == TropicalDesignComponents.BadgeTone.GOLD,
            bottomMarginDp = 14f
        )

        // Section Title & Version Header
        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        }

        val titleCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(8)
            }
        }
        titleCol.addView(TextView(context).apply {
            text = "AI Services & Validation"
            textSize = EverydayTropicalTheme.Typography.CARD_TITLE_SP
            typeface = EverydayTropicalTheme.serifBold(context)
            tag = "editorial_serif"
            setTextColor(Color.parseColor(p.textPrimary))
        })
        titleCol.addView(TextView(context).apply {
            text = "Config v${health.configVersion} · Centralized validation chain"
            textSize = EverydayTropicalTheme.Typography.METADATA_SP
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(p.textSecondary))
            setPadding(0, dp(2), 0, 0)
        })
        headerRow.addView(titleCol)

        val statusSummaryLabel = when {
            health.activeProvider == LocalAiFallbackPolicy.PROVIDER -> "Offline Ready"
            health.isAvailable -> "Connected"
            health.isChecking -> "Checking"
            else -> "Attention"
        }
        headerRow.addView(TropicalDesignComponents.statusIndicator(context, statusSummaryLabel, tone))
        root.addView(headerRow)

        val statusBannerText = when {
            health.activeProvider == LocalAiFallbackPolicy.PROVIDER ->
                "Ready · Offline Gemma active on this phone. Image validation runs without PC or internet."
            else -> health.effectiveUiStatus().removePrefix("AI STATUS: ")
        }
        root.addView(TextView(context).apply {
            text = statusBannerText
            textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(p.textPrimary))
            setLineSpacing(dp(2).toFloat(), 1f)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = TropicalDesignComponents.cardDrawable(
                context = context,
                fillHex = when (tone) {
                    TropicalDesignComponents.BadgeTone.SUCCESS -> p.greenSoft
                    TropicalDesignComponents.BadgeTone.GOLD -> p.accentGoldSoft
                    TropicalDesignComponents.BadgeTone.WARNING -> p.amberSoft
                    TropicalDesignComponents.BadgeTone.ERROR -> p.errorSoft
                    TropicalDesignComponents.BadgeTone.NEUTRAL -> p.surfaceAlt
                },
                strokeHex = p.border,
                cornerDp = 12f
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        })

        // On-device model configuration
        val modelPanel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = TropicalDesignComponents.cardDrawable(
                context = context,
                fillHex = p.surfaceAlt,
                strokeHex = p.border,
                cornerDp = 12f
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        }
        modelPanel.addView(TextView(context).apply {
            text = "Gemma 4 E2B (On-device)"
            textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(p.textPrimary))
        })
        modelPanel.addView(TextView(context).apply {
            text = OnDeviceModelStore.status(context)
            textSize = EverydayTropicalTheme.Typography.METADATA_SP
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(p.textSecondary))
            setPadding(0, dp(3), 0, dp(8))
        })
        modelPanel.addView(android.widget.Switch(context).apply {
            text = "Use offline fallback"
            textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(p.textPrimary))
            minimumHeight = dp(48)
            contentDescription = "Toggle offline AI validation fallback"
            isChecked = OnDeviceModelStore.enabled(context)
            setOnCheckedChangeListener { _, enabled ->
                OnDeviceModelStore.setEnabled(context, enabled)
                onRefresh()
            }
        })

        val offlineTestReady = OnDeviceModelStore.isReady(context)
        val offlineTestBtn = TropicalDesignComponents.secondaryButton(
            context = context,
            label = "Test Offline AI (No Points Impact)",
            accentGold = false
        ) {
            if (!offlineTestReady) return@secondaryButton
            android.widget.Toast.makeText(context, "Testing image locally…", android.widget.Toast.LENGTH_SHORT).show()
            ResourceAwareTaskCoordinator.enqueueUnique(
                taskKey = "offline_ai_test",
                priority = ResourceAwareTaskCoordinator.TaskPriority.P1_INTERACTIVE,
                isCpuHeavy = true
            ) {
                val message = runCatching { OnDeviceAiFallback.test(context.applicationContext) }
                    .getOrElse { "Offline test failed; proof stays pending. ${it.javaClass.simpleName}" }
                Handler(Looper.getMainLooper()).post {
                    android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_LONG).show()
                    onRefresh()
                }
            }
        }.apply {
            isEnabled = offlineTestReady
            alpha = if (offlineTestReady) 1f else 0.55f
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        modelPanel.addView(offlineTestBtn)

        if (!OnDeviceModelStore.modelFile(context).isFile || (!OnDeviceModelStore.isReady(context) && OnDeviceModelStore.enabled(context))) {
            modelPanel.addView(
                TropicalDesignComponents.secondaryButton(
                    context = context,
                    label = "Download or Repair Model (2.59 GB · Wi-Fi / Mobile Data)",
                    accentGold = true
                ) {
                    TropicalDesignComponents.confirmationDialog(
                        context = context,
                        title = "Download Offline Model?",
                        message = "Download the official 2.59 GB Gemma model over Wi-Fi or Mobile Data? At least 3.1 GB of free storage is required. Existing proofs and points are preserved.",
                        confirmLabel = "Download (Wi-Fi / Data)"
                    ) {
                        runCatching {
                            OnDeviceModelStore.download(
                                context.applicationContext,
                                allowMeteredWifi = true,
                                allowMobileData = true
                            )
                        }
                            .onFailure { error ->
                                android.widget.Toast.makeText(context, error.message, android.widget.Toast.LENGTH_LONG).show()
                            }
                        onRefresh()
                    }
                }.apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(8) }
                }
            )
        }
        root.addView(modelPanel)

        // Primary provider row + Sync action
        val taufaCheckTime = if (health.lastHealthCheck.length >= 19) health.lastHealthCheck.substring(11, 19) else "Not checked yet"
        val taufaLatency = if (health.responseLatencyMs > 0) " · ${health.responseLatencyMs} ms" else ""
        val taufaConnected = health.taufaStatus == "CONNECTED"
        val providerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = TropicalDesignComponents.cardDrawable(context, fillHex = p.surfaceAlt, strokeHex = p.border, cornerDp = 12f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        }
        val taufaTextCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(8)
            }
        }
        taufaTextCol.addView(TextView(context).apply {
            text = "Primary Provider: Taufa AI"
            textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(p.textPrimary))
        })
        taufaTextCol.addView(TextView(context).apply {
            text = if (health.activeProvider == LocalAiFallbackPolicy.PROVIDER && !taufaConnected) {
                "PC/cloud route unavailable · offline fallback ready"
            } else {
                "Last checked: $taufaCheckTime$taufaLatency"
            }
            textSize = EverydayTropicalTheme.Typography.METADATA_SP
            typeface = EverydayTropicalTheme.monoRegular(context)
            tag = "telemetry_type"
            setTextColor(Color.parseColor(p.textSecondary))
            setPadding(0, dp(2), 0, 0)
        })
        providerRow.addView(taufaTextCol)
        providerRow.addView(
            TropicalDesignComponents.connectionStatusIndicator(
                context = context,
                label = if (taufaConnected) "Connected" else health.taufaStatus.lowercase().replaceFirstChar(Char::titlecase),
                tone = if (taufaConnected) TropicalDesignComponents.BadgeTone.SUCCESS else TropicalDesignComponents.BadgeTone.WARNING
            )
        )
        root.addView(providerRow)

        val pendingUploads = runCatching {
            PersistentUploadQueueManager.getPendingRecords(context).size
        }.getOrDefault(0)
        val syncTime = if (health.lastSyncTimestamp.length >= 19) health.lastSyncTimestamp.substring(11, 19) else "Not synced"
        val footerText = buildString {
            append("Active: ${health.activeProvider.replace('_', ' ')}")
            append(" · Synced: $syncTime")
            if (pendingUploads > 0) {
                append(" · Uploads: $pendingUploads pending")
            }
        }
        root.addView(TextView(context).apply {
            text = footerText
            textSize = EverydayTropicalTheme.Typography.METADATA_SP
            typeface = EverydayTropicalTheme.monoRegular(context)
            tag = "telemetry_type"
            setTextColor(Color.parseColor(p.textDim))
            setPadding(0, 0, 0, dp(10))
        })

        var retryBtnRef: TextView? = null
        retryBtnRef = TropicalDesignComponents.primaryButton(
            context = context,
            label = if (health.isChecking) "Syncing AI Service…" else "Retry & Sync AI Config",
            useGold = false,
            enabled = !health.isChecking
        ) {
            retryBtnRef?.text = "Syncing AI Service…"
            retryBtnRef?.isEnabled = false
            AiServiceHealthManager.retryAiConnectionNow(context) {
                AiServiceHealthManager.synchronizeConfigWithBackend(context, force = true) {
                    onRefresh()
                }
            }
        }
        root.addView(retryBtnRef)

        return root
    }
}

/**
 * Android JobService for the 60-minute periodic AI service health check (Part A, Section 3).
 */
class AiHealthCheckJobService : JobService() {
    override fun onStartJob(params: JobParameters?): Boolean {
        AiServiceHealthManager.executeHealthCheckAsync(
            context = applicationContext,
            force = false,
            reason = "periodic_60m_job"
        ) {
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean = true
}
