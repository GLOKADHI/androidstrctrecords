@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Phase 6: Independent heartbeat / control-status channel separated from video/capture transport.
 *
 * Reports:
 * - Camera permission & authorization
 * - Camera enabled state
 * - Screen-sharing enabled state
 * - Active capture state
 * - Whether fresh frames are being produced
 * - Last successful heartbeat
 * - Device connectivity
 *
 * Battery rule: runs ONLY during an active Strict Session or active capture; stops completely outside active sessions.
 */
object IndependentHeartbeatManager {
    private const val TAG = "IndependentHeartbeat"
    private const val FRESH_FRAME_WINDOW_MS = 5_000L
    private const val ACTIVE_INTERVAL_SECONDS = 15L

    enum class TransportHealthStatus {
        HEALTHY,
        TRANSPORT_RECEIVER_OR_DECODER_ISSUE,
        CAMERA_PERMISSION_MISSING,
        INTENTIONAL_SCREEN_SHARE_STOP
    }

    data class HeartbeatSnapshot(
        val cameraPermissionGranted: Boolean,
        val cameraEnabled: Boolean,
        val screenSharingEnabled: Boolean,
        val activeCaptureState: String,
        val freshFramesProducing: Boolean,
        val lastFrameAtMs: Long,
        val lastSuccessfulHeartbeatAtMs: Long,
        val deviceConnectivity: String,
        val videoFramesReceiving: Boolean,
        val transportHealthStatus: TransportHealthStatus
    )

    private val scheduler = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "StrictRecords-IndependentHeartbeat").apply { isDaemon = true }
    }
    private val activeSessionRunning = AtomicBoolean(false)
    @Volatile private var heartbeatFuture: ScheduledFuture<*>? = null

    @Volatile private var cameraEnabled = false
    @Volatile private var screenSharingEnabled = false
    @Volatile private var activeCaptureState = "IDLE"
    @Volatile private var lastFrameProducedElapsedMs = 0L
    @Volatile private var lastFrameProducedWallMs = 0L
    @Volatile private var lastSuccessfulHeartbeatAtMs = 0L
    @Volatile private var remoteVideoFramesReceiving = false
    @Volatile private var activeSessionId = ""

    fun updateCameraState(enabled: Boolean, captureState: String = if (enabled) "CAPTURING" else "IDLE") {
        cameraEnabled = enabled
        if (enabled || !screenSharingEnabled) {
            activeCaptureState = captureState
        }
    }

    fun updateScreenSharingState(enabled: Boolean, intentionalStop: Boolean = false) {
        screenSharingEnabled = enabled
        activeCaptureState = when {
            enabled -> "STREAMING"
            intentionalStop -> "INTENTIONALLY_STOPPED"
            cameraEnabled -> "CAPTURING"
            else -> "IDLE"
        }
    }

    fun recordFrameProduced() {
        lastFrameProducedElapsedMs = SystemClock.elapsedRealtime()
        lastFrameProducedWallMs = System.currentTimeMillis()
    }

    fun updateReceiverFrameFeedback(receiving: Boolean) {
        remoteVideoFramesReceiving = receiving
    }

    /**
     * Explicit Phase 6 classification rule:
     * If receiver stops receiving video frames while heartbeat remains fresh and screen sharing/capture
     * was not intentionally stopped, classify as TRANSPORT_RECEIVER_OR_DECODER_ISSUE.
     */
    fun classifyTransportHealth(
        sessionActive: Boolean,
        cameraPermissionGranted: Boolean,
        screenSharingEnabled: Boolean,
        activeCaptureState: String,
        videoFramesReceiving: Boolean,
        lastSuccessfulHeartbeatAgeMs: Long
    ): TransportHealthStatus {
        if (!sessionActive) return TransportHealthStatus.HEALTHY
        if (!screenSharingEnabled && activeCaptureState == "INTENTIONALLY_STOPPED") {
            return TransportHealthStatus.INTENTIONAL_SCREEN_SHARE_STOP
        }
        val heartbeatFresh = lastSuccessfulHeartbeatAgeMs in 0L..45_000L
        if (heartbeatFresh && !videoFramesReceiving &&
            (screenSharingEnabled || activeCaptureState in setOf("ACTIVE_SESSION", "CAPTURING", "STREAMING"))
        ) {
            return TransportHealthStatus.TRANSPORT_RECEIVER_OR_DECODER_ISSUE
        }
        if (!cameraPermissionGranted) return TransportHealthStatus.CAMERA_PERMISSION_MISSING
        return TransportHealthStatus.HEALTHY
    }

    fun captureSnapshot(context: Context): HeartbeatSnapshot {
        val camPerm = context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        val connected = HardwareDeviceVerifier.isNetworkOrWifiAvailable(context)
        val nowElapsed = SystemClock.elapsedRealtime()
        val freshFrames = lastFrameProducedElapsedMs > 0L && (nowElapsed - lastFrameProducedElapsedMs) <= FRESH_FRAME_WINDOW_MS
        val hbAge = if (lastSuccessfulHeartbeatAtMs > 0L) System.currentTimeMillis() - lastSuccessfulHeartbeatAtMs else 0L
        val health = classifyTransportHealth(
            sessionActive = activeSessionRunning.get(),
            cameraPermissionGranted = camPerm,
            screenSharingEnabled = screenSharingEnabled,
            activeCaptureState = activeCaptureState,
            videoFramesReceiving = remoteVideoFramesReceiving,
            lastSuccessfulHeartbeatAgeMs = hbAge
        )
        return HeartbeatSnapshot(
            cameraPermissionGranted = camPerm,
            cameraEnabled = cameraEnabled,
            screenSharingEnabled = screenSharingEnabled,
            activeCaptureState = activeCaptureState,
            freshFramesProducing = freshFrames,
            lastFrameAtMs = lastFrameProducedWallMs,
            lastSuccessfulHeartbeatAtMs = lastSuccessfulHeartbeatAtMs,
            deviceConnectivity = if (connected) "ONLINE" else "OFFLINE",
            videoFramesReceiving = remoteVideoFramesReceiving,
            transportHealthStatus = health
        )
    }

    @Synchronized
    fun startSessionHeartbeat(context: Context, sessionId: String) {
        val app = context.applicationContext
        activeSessionId = sessionId
        activeSessionRunning.set(true)
        if (activeCaptureState == "IDLE") activeCaptureState = "ACTIVE_SESSION"
        heartbeatFuture?.cancel(false)
        heartbeatFuture = scheduler.scheduleWithFixedDelay({
            runCatching { transmitHeartbeatOnce(app) }
                .onFailure { Log.w(TAG, "Independent heartbeat failed: ${it.message}") }
        }, 0L, ACTIVE_INTERVAL_SECONDS, TimeUnit.SECONDS)
    }

    @Synchronized
    fun stopSessionHeartbeat(context: Context? = null) {
        val wasActive = activeSessionRunning.getAndSet(false)
        val app = context?.applicationContext
        if (wasActive && app != null) {
            scheduler.execute { runCatching { transmitHeartbeatOnce(app, allowInactive = true) } }
        }
        activeSessionId = ""
        activeCaptureState = "IDLE"
        cameraEnabled = false
        screenSharingEnabled = false
        remoteVideoFramesReceiving = false
        heartbeatFuture?.cancel(false)
        heartbeatFuture = null
    }

    fun transmitHeartbeatOnce(context: Context, allowInactive: Boolean = false): Boolean {
        if (!activeSessionRunning.get() && !cameraEnabled && !screenSharingEnabled) {
            if (!allowInactive) return false
        }
        val app = context.applicationContext
        if (!FirebaseConfig.isCloudSyncEnabled(app) || !FirebaseAuthManager.isSignedIn(app)) return false
        val db = StrictRecordsLocalDb.getInstance(app)
        val deviceId = db.getDeviceRegistration()?.optString("device_id").orEmpty().ifBlank { "android_local" }
        val snap = captureSnapshot(app)
        val batteryPct = readBatteryPercent(app)
        val profile = StrictRecordsPowerManager.getCurrentProfile(app).name
        val accessibilityEnabled = isStrictAccessibilityEnabled(app)

        val body = JSONObject()
            .put("device_id", deviceId)
            .put("session_id", activeSessionId.ifBlank { "" })
            .put("camera_permission_granted", snap.cameraPermissionGranted)
            .put("camera_enabled", snap.cameraEnabled)
            .put("screen_sharing_enabled", snap.screenSharingEnabled)
            .put("active_capture_state", snap.activeCaptureState)
            .put("fresh_frames_producing", snap.freshFramesProducing)
            .put("last_frame_at", if (snap.lastFrameAtMs > 0L) db.nowIso() else "")
            .put("device_connectivity", snap.deviceConnectivity)
            .put("video_frames_receiving", snap.videoFramesReceiving)
            .put("battery_pct", batteryPct ?: -1)
            .put("power_profile", profile)
            .put("local_classification", snap.transportHealthStatus.name)
            .put("monitoring_required", activeSessionRunning.get())
            .put("accessibility_enabled", accessibilityEnabled)
            .put("accessibility_observation_source", "android_secure_settings")
            .put("accessibility_observation_verified", true)

        val ok = FirebaseFirestoreSyncEngine.pushDeviceHeartbeat(app, body)
        return if (ok) {
            lastSuccessfulHeartbeatAtMs = System.currentTimeMillis()
            db.setConfigValue("last_independent_heartbeat_at", db.nowIso())
            db.setConfigValue("last_transport_health_status", snap.transportHealthStatus.name)
            true
        } else {
            false
        }
    }

    private fun isStrictAccessibilityEnabled(context: Context): Boolean {
        return runCatching {
            val enabled = Settings.Secure.getInt(context.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0) == 1
            if (!enabled) return@runCatching false
            val configured = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
            val expected = android.content.ComponentName(context, StrictAccessibilityService::class.java).flattenToString()
            configured.split(':').any { it.equals(expected, ignoreCase = true) }
        }.getOrDefault(false)
    }

    private fun readBatteryPercent(context: Context): Int? {
        return try {
            val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            if (level >= 0 && scale > 0) (level * 100) / scale else null
        } catch (_: Exception) {
            null
        }
    }
}
