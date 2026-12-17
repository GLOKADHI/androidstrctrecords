@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import android.media.AudioManager
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import androidx.core.app.NotificationManagerCompat

/**
 * Probes live Android MediaSession / NotificationListener access without fabricating
 * playback state. Distinguishes missing notification-listener permission from an
 * active media app that does not expose a usable PlaybackState.
 */
object MediaAccessProbe {

    enum class MediaAccessStatus {
        AVAILABLE,
        LISTENER_PERMISSION_MISSING,
        UNAVAILABLE_UNEXPOSED
    }

    data class ObservedControllerInfo(
        val packageName: String,
        val playbackState: Int? = null,
        val hasUsablePlaybackState: Boolean = playbackState != null
    )

    data class ProbeResult(
        val status: MediaAccessStatus,
        val activeSessions: List<MediaController> = emptyList(),
        val observedSessions: List<ObservedControllerInfo> = emptyList(),
        val unexposedActivePackages: Set<String> = emptySet(),
        val reason: String = ""
    ) {
        val isAvailable: Boolean
            get() = status == MediaAccessStatus.AVAILABLE
    }

    fun isNotificationListenerEnabled(context: Context): Boolean {
        val app = context.applicationContext
        val enabledViaCompat = runCatching {
            NotificationManagerCompat.getEnabledListenerPackages(app).contains(app.packageName)
        }.getOrDefault(false)
        return enabledViaCompat || StrictMediaNotificationListener.isNotificationAccessGranted(app)
    }

    fun isPlaybackStateUsable(playbackState: PlaybackState?): Boolean = playbackState != null

    fun inspect(
        context: Context,
        allowlistedPackages: Set<String> = emptySet(),
        foregroundPackage: String? = null,
        isAudioActive: Boolean? = null
    ): ProbeResult {
        val app = context.applicationContext
        if (!isNotificationListenerEnabled(app)) {
            return ProbeResult(
                status = MediaAccessStatus.LISTENER_PERMISSION_MISSING,
                reason = "Notification access permission is not enabled for StrictRecords."
            )
        }

        val msm = app.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
            ?: return ProbeResult(
                status = MediaAccessStatus.UNAVAILABLE_UNEXPOSED,
                reason = "MediaSessionManager system service is unavailable."
            )

        val controllers = try {
            msm.getActiveSessions(StrictMediaNotificationListener.getComponentName(app)).orEmpty()
        } catch (_: SecurityException) {
            return ProbeResult(
                status = MediaAccessStatus.LISTENER_PERMISSION_MISSING,
                reason = "MediaSessionManager.getActiveSessions threw SecurityException."
            )
        } catch (e: Exception) {
            return ProbeResult(
                status = MediaAccessStatus.UNAVAILABLE_UNEXPOSED,
                reason = "MediaSessionManager query failed: ${e.javaClass.simpleName}"
            )
        }

        val observed = controllers.map { ctrl ->
            val pb = runCatching { ctrl.playbackState }.getOrNull()
            ObservedControllerInfo(
                packageName = ctrl.packageName.orEmpty().trim(),
                playbackState = pb?.state,
                hasUsablePlaybackState = isPlaybackStateUsable(pb)
            )
        }

        val audioActive = isAudioActive ?: runCatching {
            (app.getSystemService(Context.AUDIO_SERVICE) as? AudioManager)?.isMusicActive == true
        }.getOrDefault(false)

        val resolvedFg = foregroundPackage?.trim()?.takeIf { it.isNotEmpty() }
            ?: HardwareDeviceVerifier.lastAccessibilityForegroundPkg.trim().takeIf { it.isNotEmpty() }

        val evaluated = inspectObserved(
            listenerEnabled = true,
            observedSessions = observed,
            allowlistedPackages = allowlistedPackages,
            foregroundPackage = resolvedFg,
            isAudioActive = audioActive,
            securityException = false
        )
        return evaluated.copy(activeSessions = controllers)
    }

    internal fun inspectObserved(
        listenerEnabled: Boolean,
        observedSessions: List<ObservedControllerInfo>,
        allowlistedPackages: Set<String> = emptySet(),
        foregroundPackage: String? = null,
        isAudioActive: Boolean = false,
        securityException: Boolean = false
    ): ProbeResult {
        if (!listenerEnabled || securityException) {
            return ProbeResult(
                status = MediaAccessStatus.LISTENER_PERMISSION_MISSING,
                observedSessions = observedSessions,
                reason = if (securityException) {
                    "MediaSessionManager access denied (SecurityException)."
                } else {
                    "Notification access permission is missing."
                }
            )
        }

        val normalizedAllowlist = allowlistedPackages
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()

        val unexposed = linkedSetOf<String>()
        for (session in observedSessions) {
            val pkg = session.packageName.trim()
            if (pkg.isEmpty()) continue
            val isTarget = normalizedAllowlist.isEmpty() || pkg in normalizedAllowlist
            if (isTarget && !session.hasUsablePlaybackState) {
                unexposed.add(pkg)
            }
        }

        val cleanFg = foregroundPackage?.trim().orEmpty()
        if (isAudioActive && cleanFg.isNotEmpty()) {
            val fgInScope = normalizedAllowlist.isEmpty() || cleanFg in normalizedAllowlist
            val hasUsableFgController = observedSessions.any {
                it.packageName.trim() == cleanFg && it.hasUsablePlaybackState
            }
            if (fgInScope && !hasUsableFgController) {
                unexposed.add(cleanFg)
            }
        }

        val hasAnyUsableAllowlistedPlaying = observedSessions.any {
            val pkg = it.packageName.trim()
            val inScope = normalizedAllowlist.isEmpty() || pkg in normalizedAllowlist
            inScope && it.hasUsablePlaybackState && it.playbackState == PlaybackState.STATE_PLAYING
        }

        if (unexposed.isNotEmpty() && !hasAnyUsableAllowlistedPlaying) {
            return ProbeResult(
                status = MediaAccessStatus.UNAVAILABLE_UNEXPOSED,
                observedSessions = observedSessions,
                unexposedActivePackages = unexposed,
                reason = "Media session for ${unexposed.joinToString()} did not expose a usable PlaybackState."
            )
        }

        return ProbeResult(
            status = MediaAccessStatus.AVAILABLE,
            observedSessions = observedSessions,
            unexposedActivePackages = unexposed,
            reason = "MediaSession access available."
        )
    }

    fun getStatus(
        context: Context,
        allowlistedPackages: Set<String> = emptySet(),
        foregroundPackage: String? = null,
        isAudioActive: Boolean? = null
    ): MediaAccessStatus = inspect(context, allowlistedPackages, foregroundPackage, isAudioActive).status

    fun statusLabel(status: MediaAccessStatus): String = when (status) {
        MediaAccessStatus.AVAILABLE -> "Available"
        MediaAccessStatus.LISTENER_PERMISSION_MISSING -> "Notification access missing"
        MediaAccessStatus.UNAVAILABLE_UNEXPOSED -> "Detection unavailable"
    }
}
