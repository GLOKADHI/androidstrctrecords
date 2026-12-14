@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Computes and caches fresh, timestamped service health across all 7 independent components:
 * 1. Gemma model availability
 * 2. Shared authoritative backend availability (HTTP or Supabase Edge Function)
 * 3. Evidence upload service
 * 4. Evidence analysis provider
 * 5. Windows EXE connection
 * 6. Android connection
 * 7. Synchronization status
 *
 * Never treats cached historic success as current Online, and never conflates Gemma readiness
 * with Shared Backend or Windows EXE readiness.
 */
object ServiceHealthMatrixManager {

    private const val TTL_MS = 35_000L
    private const val COOLDOWN_MS = 4_000L
    private val probeExecutor = Executors.newCachedThreadPool { r ->
        Thread(r, "StrictHealthProbe").apply { isDaemon = true }
    }

    @Volatile
    private var latestSnapshot: GeminiHelpChatModels.ServiceHealthSnapshot? = null
    private val probeInFlight = AtomicBoolean(false)
    private val pendingProbeCallbacks = CopyOnWriteArrayList<(GeminiHelpChatModels.ServiceHealthSnapshot) -> Unit>()

    fun getLastSnapshot(context: Context): GeminiHelpChatModels.ServiceHealthSnapshot {
        val current = latestSnapshot
        if (current != null && (System.currentTimeMillis() - current.checkedAtMs) <= TTL_MS) {
            return current
        }
        return buildLocalBaselineSnapshot(context)
    }

    /**
     * Probing is coalesced across concurrent callers so rapid tab switches or sheet opens
     * never fire duplicate HTTP / Supabase health probes.
     */
    fun probeAllAsync(
        context: Context,
        forceRefresh: Boolean = true,
        onComplete: (GeminiHelpChatModels.ServiceHealthSnapshot) -> Unit
    ) {
        val app = context.applicationContext
        val cached = latestSnapshot
        val ageMs = if (cached != null) System.currentTimeMillis() - cached.checkedAtMs else Long.MAX_VALUE
        if ((!forceRefresh && cached != null && ageMs <= TTL_MS) || (cached != null && ageMs <= COOLDOWN_MS)) {
            onComplete(cached)
            return
        }
        pendingProbeCallbacks.add(onComplete)
        if (!probeInFlight.compareAndSet(false, true)) {
            // Coalesced onto active in-flight probe
            return
        }
        probeExecutor.execute {
            var snap = cached ?: buildLocalBaselineSnapshot(app)
            try {
                snap = probeAllBlocking(app)
            } finally {
                probeInFlight.set(false)
                val callbacks = ArrayList(pendingProbeCallbacks)
                pendingProbeCallbacks.clear()
                for (cb in callbacks) {
                    runCatching { cb(snap) }
                }
            }
        }
    }

    /**
     * Budget-aware non-destructive health probe for a UI destination.
     * Enforces the 15,000 ms responsiveness budget without aborting an in-flight probe.
     */
    fun probeAllWithBudgetAsync(
        context: Context,
        destination: String,
        forceRefresh: Boolean = true,
        onBudgetUpdate: ((NavigationLoadBudgetController.DestinationBudgetSnapshot) -> Unit)? = null,
        onComplete: (GeminiHelpChatModels.ServiceHealthSnapshot) -> Unit
    ) {
        val cached = latestSnapshot
        val controller = NavigationLoadBudgetController.shared
        controller.beginNavigation(
            destination = destination,
            hasCachedData = cached != null,
            onRetry = {
                probeAllWithBudgetAsync(context, destination, forceRefresh = true, onBudgetUpdate, onComplete)
            },
            onStateChanged = onBudgetUpdate
        )
        controller.registerDependency(
            destination = destination,
            source = NavigationLoadBudgetController.DependencySource.BACKEND_API,
            dependencyKey = "service_health_matrix",
            description = "Probing Shared Backend, Gemma AI & Sync status",
            isBackgroundSafeTask = true
        )
        probeAllAsync(context, forceRefresh = forceRefresh) { snap ->
            controller.markDependencyResolved(destination, "service_health_matrix")
            controller.markFreshDataLoaded(destination)
            onComplete(snap)
        }
    }

    fun probeAllBlocking(context: Context): GeminiHelpChatModels.ServiceHealthSnapshot {
        val app = context.applicationContext
        val nowMs = System.currentTimeMillis()
        val hasNet = HardwareDeviceVerifier.isNetworkOrWifiAvailable(app)

        // Probe Shared Backend HTTP endpoint (/api/gemini-help/health) first, else Supabase Edge Function
        var remoteJson: JSONObject? = null
        var remoteKind = "NONE"

        val httpHealth = GeminiHelpChatClient.probeSharedHttpHealthBlocking(app)
        if (httpHealth != null && httpHealth.optBoolean("success", false)) {
            remoteJson = httpHealth
            remoteKind = "SHARED_HTTP"
        } else if (hasNet && SupabaseConfig.isConfigured(app) && SupabaseAuthManager.isSignedIn(app)) {
            val supaHealth = GeminiHelpChatClient.probeSupabaseHealthBlocking(app)
            if (supaHealth != null && supaHealth.optBoolean("success", false)) {
                remoteJson = supaHealth
                remoteKind = "SUPABASE_CLOUD"
            }
        }

        val comps = remoteJson?.optJSONObject("components")
        val onDeviceInstalledVerified = runCatching { OnDeviceModelStore.isReady(app) }.getOrDefault(false)
        val onDeviceRuntimeVerified = runCatching { OnDeviceAiFallback.isRuntimeVerified(app) }.getOrDefault(false)
        val onDeviceReady = runCatching { OnDeviceAiFallback.isChatReady(app) }.getOrDefault(false)
        val onDeviceFailed = runCatching { OnDeviceAiFallback.runtimeFailed(app) }.getOrDefault(false)
        val onDeviceErr = runCatching { OnDeviceAiFallback.lastRuntimeError(app) }.getOrDefault("")
        val onDeviceVision = runCatching { OnDeviceAiFallback.supportsVision(app) }.getOrDefault(false)

        fun comp(key: String, defaultLabel: String): JSONObject? = comps?.optJSONObject(key)

        val remoteGemma = comp("gemma_model", "Gemma AI")
        val remoteGemmaOk = remoteGemma?.optBoolean("online", false) == true
        val gemmaOk = onDeviceRuntimeVerified || remoteGemmaOk
        val gemmaStatus = when {
            remoteGemmaOk || (onDeviceReady && onDeviceRuntimeVerified) -> "ONLINE"
            onDeviceFailed -> "ERROR"
            onDeviceInstalledVerified -> "UNVERIFIED"
            else -> "PENDING_MODEL"
        }
        val gemmaDetail = when {
            onDeviceRuntimeVerified && remoteGemmaOk -> "Local E2B verified & Server Gemma ready"
            onDeviceRuntimeVerified -> "On-device Gemma 4 E2B verified (${OnDeviceAiFallback.activeVisionBackend(app)})"
            remoteGemmaOk -> remoteGemma?.optString("detail", "Server Gemma ready").orEmpty()
            onDeviceFailed -> onDeviceErr.ifBlank { "On-device Gemma runtime failed" }
            onDeviceInstalledVerified -> "Model downloaded (SHA-256 OK) — tap Test Model to verify inference"
            else -> "PENDING_MODEL — install/verify Gemma 4 E2B or connect PC server"
        }

        val backendOnline = remoteJson?.optBoolean("authoritative_backend_ready", false) == true
        val backendDetail = when (remoteKind) {
            "SHARED_HTTP" -> "Shared backend API reachable"
            "SUPABASE_CLOUD" -> "Cloud Supabase backend reachable"
            else -> if (hasNet) "Shared backend unreachable (actions queue locally)" else "Device offline (actions queue locally)"
        }

        val remoteUpload = comp("evidence_upload", "Evidence Upload")
        val uploadOk = if (remoteKind != "NONE") (remoteUpload?.optBoolean("online", true) ?: true) else false
        val uploadDetail = when {
            uploadOk && remoteKind == "SUPABASE_CLOUD" -> "Cloud upload ready"
            uploadOk -> remoteUpload?.optString("detail", "Upload endpoint ready").orEmpty()
            else -> "Offline · uploads pause as PENDING_SYNC"
        }

        val remoteAnalysis = comp("evidence_analysis", "Evidence Analysis")
        val remoteVisionOk = remoteAnalysis?.optBoolean("online", false) == true
        val analysisOk = remoteVisionOk || onDeviceVision
        val analysisStatus = when {
            remoteVisionOk || onDeviceVision -> "ONLINE"
            gemmaOk -> "NO_VISION"
            else -> "OFFLINE"
        }
        val analysisDetail = when {
            remoteVisionOk && onDeviceVision -> "Server & On-device Vision ready"
            remoteVisionOk -> remoteAnalysis?.optString("detail", "Server vision analysis ready").orEmpty()
            onDeviceVision -> "On-device Gemma Vision ready"
            gemmaOk -> "Active model does not support image analysis"
            else -> "Vision analysis unavailable"
        }

        val remoteWin = comp("windows_exe", "Windows PC Sync")
        val windowsOnline = remoteWin?.optBoolean("online", false) == true
        val pendingWinCount = remoteWin?.optInt("pending_sync_count", 0) ?: 0
        val winDetail = remoteWin?.optString("detail").orEmpty().ifBlank {
            if (windowsOnline) "Windows PC connected" else "Windows PC offline (not required for backend ops)"
        }

        val pendingLocalOps = runCatching {
            val localDb = StrictRecordsLocalDb.getInstance(app)
            GeminiAssistantEngine.listPendingSyncRequests(app).size +
                SupabaseOutboxStore.getPendingBatch(localDb).size
        }.getOrDefault(0)
        val totalPendingSync = pendingLocalOps + pendingWinCount
        val syncOnline = backendOnline && totalPendingSync == 0
        val syncStatus = when {
            totalPendingSync > 0 -> "PENDING_SYNC"
            backendOnline -> "SYNCED"
            else -> "OFFLINE_QUEUE"
        }
        val syncDetail = if (totalPendingSync > 0) {
            "$totalPendingSync queued item(s) waiting for sync"
        } else if (backendOnline) {
            "All balances & actions synchronized"
        } else {
            "Waiting for backend connection"
        }

        val snapshot = GeminiHelpChatModels.ServiceHealthSnapshot(
            gemmaModel = GeminiHelpChatModels.ServiceComponentHealth(
                key = "gemma_model",
                label = "Gemma Model",
                status = gemmaStatus,
                online = gemmaOk,
                checkedAtMs = nowMs,
                freshnessTtlMs = TTL_MS,
                detail = gemmaDetail
            ),
            sharedBackend = GeminiHelpChatModels.ServiceComponentHealth(
                key = "shared_backend",
                label = "Shared Backend",
                status = if (backendOnline) "ONLINE" else "OFFLINE",
                online = backendOnline,
                checkedAtMs = nowMs,
                freshnessTtlMs = TTL_MS,
                detail = backendDetail
            ),
            evidenceUpload = GeminiHelpChatModels.ServiceComponentHealth(
                key = "evidence_upload",
                label = "Evidence Upload",
                status = if (uploadOk) "ONLINE" else "OFFLINE",
                online = uploadOk,
                checkedAtMs = nowMs,
                freshnessTtlMs = TTL_MS,
                detail = uploadDetail
            ),
            evidenceAnalysis = GeminiHelpChatModels.ServiceComponentHealth(
                key = "evidence_analysis",
                label = "Evidence Analysis",
                status = analysisStatus,
                online = analysisOk,
                checkedAtMs = nowMs,
                freshnessTtlMs = TTL_MS,
                detail = analysisDetail
            ),
            windowsExe = GeminiHelpChatModels.ServiceComponentHealth(
                key = "windows_exe",
                label = "Windows PC Sync",
                status = if (windowsOnline) "ONLINE" else "OFFLINE",
                online = windowsOnline,
                checkedAtMs = nowMs,
                freshnessTtlMs = TTL_MS,
                detail = winDetail
            ),
            androidConnection = GeminiHelpChatModels.ServiceComponentHealth(
                key = "android_connection",
                label = "Android Connection",
                status = if (hasNet) "ONLINE" else "OFFLINE",
                online = hasNet,
                checkedAtMs = nowMs,
                freshnessTtlMs = TTL_MS,
                detail = if (hasNet) "Network interface active" else "No active Wi-Fi or cellular data"
            ),
            synchronization = GeminiHelpChatModels.ServiceComponentHealth(
                key = "synchronization",
                label = "Synchronization",
                status = syncStatus,
                online = syncOnline,
                checkedAtMs = nowMs,
                freshnessTtlMs = TTL_MS,
                detail = syncDetail
            ),
            checkedAtMs = nowMs
        )
        latestSnapshot = snapshot
        return snapshot
    }

    private fun buildLocalBaselineSnapshot(context: Context): GeminiHelpChatModels.ServiceHealthSnapshot {
        val app = context.applicationContext
        val nowMs = System.currentTimeMillis()
        val hasNet = HardwareDeviceVerifier.isNetworkOrWifiAvailable(app)
        val gemmaInstalled = runCatching { OnDeviceModelStore.isReady(app) }.getOrDefault(false)
        val gemmaVerified = runCatching { OnDeviceAiFallback.isRuntimeVerified(app) }.getOrDefault(false)
        val pendingCount = runCatching { GeminiAssistantEngine.listPendingSyncRequests(app).size }.getOrDefault(0)
        return GeminiHelpChatModels.ServiceHealthSnapshot(
            gemmaModel = GeminiHelpChatModels.ServiceComponentHealth(
                key = "gemma_model",
                label = "Gemma Model",
                status = when {
                    gemmaVerified -> "ONLINE"
                    gemmaInstalled -> "UNVERIFIED"
                    else -> "CHECKING"
                },
                online = gemmaVerified,
                checkedAtMs = nowMs,
                freshnessTtlMs = TTL_MS,
                detail = when {
                    gemmaVerified -> "On-device Gemma verified"
                    gemmaInstalled -> "Model installed — runtime verification pending"
                    else -> "Checking Gemma availability…"
                }
            ),
            sharedBackend = GeminiHelpChatModels.ServiceComponentHealth(
                key = "shared_backend",
                label = "Shared Backend",
                status = "CHECKING",
                online = false,
                checkedAtMs = nowMs,
                freshnessTtlMs = TTL_MS,
                detail = "Probing shared backend…"
            ),
            evidenceUpload = GeminiHelpChatModels.ServiceComponentHealth(
                key = "evidence_upload",
                label = "Evidence Upload",
                status = "CHECKING",
                online = false,
                checkedAtMs = nowMs,
                freshnessTtlMs = TTL_MS,
                detail = "Checking upload service…"
            ),
            evidenceAnalysis = GeminiHelpChatModels.ServiceComponentHealth(
                key = "evidence_analysis",
                label = "Evidence Analysis",
                status = if (gemmaVerified) "ONLINE" else if (gemmaInstalled) "UNVERIFIED" else "CHECKING",
                online = gemmaVerified,
                checkedAtMs = nowMs,
                freshnessTtlMs = TTL_MS,
                detail = if (gemmaVerified) "On-device vision verified" else if (gemmaInstalled) "Model installed — verify runtime" else "Checking vision analysis…"
            ),
            windowsExe = GeminiHelpChatModels.ServiceComponentHealth(
                key = "windows_exe",
                label = "Windows PC Sync",
                status = "CHECKING",
                online = false,
                checkedAtMs = nowMs,
                freshnessTtlMs = TTL_MS,
                detail = "Checking Windows PC connection…"
            ),
            androidConnection = GeminiHelpChatModels.ServiceComponentHealth(
                key = "android_connection",
                label = "Android Connection",
                status = if (hasNet) "ONLINE" else "OFFLINE",
                online = hasNet,
                checkedAtMs = nowMs,
                freshnessTtlMs = TTL_MS,
                detail = if (hasNet) "Network interface active" else "Device network offline"
            ),
            synchronization = GeminiHelpChatModels.ServiceComponentHealth(
                key = "synchronization",
                label = "Synchronization",
                status = if (pendingCount > 0) "PENDING_SYNC" else "CHECKING",
                online = false,
                checkedAtMs = nowMs,
                freshnessTtlMs = TTL_MS,
                detail = if (pendingCount > 0) "$pendingCount local queued action(s)" else "Checking sync status…"
            ),
            checkedAtMs = nowMs
        )
    }

    internal fun httpGetJson(urlStr: String, headers: Map<String, String> = emptyMap(), timeoutMs: Int = 2_500): JSONObject? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                instanceFollowRedirects = false
                headers.forEach { (k, v) -> setRequestProperty(k, v) }
            }
            val code = conn.responseCode
            if (code in 200..299) {
                val body = conn.inputStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                if (body.isNotBlank()) JSONObject(body) else null
            } else null
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }
}
