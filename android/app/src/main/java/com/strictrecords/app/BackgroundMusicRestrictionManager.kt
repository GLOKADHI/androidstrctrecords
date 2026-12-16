@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import androidx.core.app.NotificationCompat
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Part C (Sections 13–19): Background & Foreground Music/Video Playback Restriction Manager.
 *
 * Monitors active Android MediaSessions (`MediaSessionManager` + `StrictMediaNotificationListener`)
 * and enforces deterministic playback permissions via `MediaRestrictionPolicyEngine` and
 * `DisciplineScoringRules`.
 */
object BackgroundMusicRestrictionManager {
    private const val TAG = "RestrictedPlayback"
    const val CHANNEL_ID = "strict_music_restriction_alerts"
    val MONITORED_MUSIC_PACKAGES = setOf(
        "com.spotify.music",
        "com.spotify.lite",
        "com.sec.android.app.music",
        "com.gaana",
        "com.jio.media.jiobeats"
    )
    private val workerDelegate = lazy {
        HandlerThread("StrictRecords-MediaControl", android.os.Process.THREAD_PRIORITY_BACKGROUND)
            .apply { start() }.let { Handler(it.looper) }
    }
    private val worker by workerDelegate
    private val checkQueued = AtomicBoolean(false)
    private val enforcer = RestrictedPlaybackEnforcer()
    private data class Subscription(val controller: MediaController, val callback: MediaController.Callback)
    private val subscriptions = mutableMapOf<MediaSession.Token, Subscription>()
    private val rechecks = mutableMapOf<MediaSession.Token, Runnable>()
    private var collegePassRecheck: Runnable? = null
    private val lastStatus = mutableMapOf<String, String>()
    private var fallbackAt = 0L

    fun isMonitoredMusicPackage(packageName: String?): Boolean =
        TargetAppMonitoringPolicy.targetForPackage(packageName)?.isMusic == true

    fun isMonitoredPlaybackPackage(packageName: String?): Boolean {
        if (packageName.isNullOrBlank() || packageName == "com.strictrecords.app") return false
        if (packageName in TargetAppMonitoringPolicy.DEFAULT_FINANCIAL_PACKAGES) return false
        return TargetAppMonitoringPolicy.isTargetPackage(packageName) ||
            packageName in MediaRestrictionPolicyEngine.MUSIC_PACKAGES ||
            packageName in MediaRestrictionPolicyEngine.VIDEO_AND_OTT_PACKAGES ||
            packageName in MediaRestrictionPolicyEngine.SOCIAL_VIDEO_PACKAGES
    }

    fun isMediaSessionControlAvailable(context: Context): Boolean =
        StrictMediaNotificationListener.isNotificationAccessGranted(context)

    fun mayControlPackageSession(context: Context, packageName: String?): Boolean {
        if (packageName.isNullOrBlank() || packageName == context.packageName) return false
        if (FinancialSafePause.isPauseActive(context) || FinancialSafePause.isProtectedFinancialPackage(context, packageName)) return false
        if (packageName in TargetAppMonitoringPolicy.DEFAULT_FINANCIAL_PACKAGES) return false
        if (TargetAppMonitoringPolicy.mayMonitor(context, packageName)) return true
        if (!TargetAppMonitoringPolicy.hasUsageConsent(context)) return false
        return packageName in MediaRestrictionPolicyEngine.ALL_MONITORED_MEDIA_PACKAGES
    }

    fun evaluatePackageRestriction(context: Context, packageName: String): DisciplineScoringRules.RestrictionDecision {
        val db = StrictRecordsLocalDb.getInstance(context)
        val baseDecision = DisciplineScoringRules.evaluateRestrictionDecision(
            db.getScore(db.nowDate(), false),
            packageName,
            appLocks = db.getRemoteAppLocks(),
            isEducationalUnlockActive = db.isEducationalUnlockActive(),
            context = context,
            db = db
        )
        val mediaPolicy = MediaRestrictionPolicyEngine.evaluateLivePackage(context, packageName, "PLAYING")
        if (mediaPolicy.isBlockedOrExpired && !baseDecision.isRestricted) {
            return baseDecision.copy(
                action = "RESTRICTED",
                isRestricted = true,
                reason = mediaPolicy.reason,
                effectivePrivilegeDecision = "BLOCK"
            )
        }
        return baseDecision
    }

    fun onActiveSessionsChanged(context: Context, controllers: List<MediaController>?) {
        val app = context.applicationContext
        worker.post { reconcile(app, controllers.orEmpty()) }
    }

    private fun reconcile(context: Context, controllers: List<MediaController>) {
        val pass = CollegeMusicPassManager.getOrRolloverTodayPass(context)
        val permitted = controllers.filter {
            it.packageName != context.packageName &&
                (
                    (isMonitoredPlaybackPackage(it.packageName) || it.packageName in MediaRestrictionPolicyEngine.BROWSER_MEDIA_PACKAGES) &&
                        mayControlPackageSession(context, it.packageName)
                    || (pass.state == CollegeMusicPassManager.PassState.MUSIC_UNLOCKED && it.packageName in pass.allowedMusicPackages)
                )
        }
        val current = permitted.map { it.sessionToken }.toSet()
        subscriptions.keys.toList().filter { it !in current }.forEach { detach(it) }
        for (controller in permitted) {
            val token = controller.sessionToken
            if (token !in subscriptions) {
                val callback = object : MediaController.Callback() {
                    override fun onPlaybackStateChanged(state: PlaybackState?) {
                        if (state != null) enforce(context, controller)
                    }
                    override fun onSessionDestroyed() {
                        detach(token)
                        syncCollegeMusicPassPlayback(context, subscriptions.values.map { it.controller })
                    }
                }
                runCatching {
                    controller.registerCallback(callback, worker)
                    subscriptions[token] = Subscription(controller, callback)
                }.onFailure { Log.w(TAG, "Session callback unavailable: ${it.javaClass.simpleName}") }
            }
            enforce(context, controller)
        }
        syncCollegeMusicPassPlayback(context, controllers)
    }

    data class ObservedMediaSession(
        val packageName: String,
        val playbackState: Int
    )

    internal fun mapAndroidPlaybackState(playbackState: Int): CollegeMusicPassManager.PlaybackDetectionState {
        return when (playbackState) {
            PlaybackState.STATE_PLAYING -> CollegeMusicPassManager.PlaybackDetectionState.PLAYING
            PlaybackState.STATE_BUFFERING,
            PlaybackState.STATE_CONNECTING -> CollegeMusicPassManager.PlaybackDetectionState.BUFFERING
            PlaybackState.STATE_PAUSED -> CollegeMusicPassManager.PlaybackDetectionState.PAUSED
            PlaybackState.STATE_STOPPED -> CollegeMusicPassManager.PlaybackDetectionState.STOPPED
            PlaybackState.STATE_NONE -> CollegeMusicPassManager.PlaybackDetectionState.NO_PLAYBACK
            else -> CollegeMusicPassManager.PlaybackDetectionState.PAUSED
        }
    }

    private fun queryActiveControllersOrNull(context: Context): List<MediaController>? {
        if (!isMediaSessionControlAvailable(context)) return null
        return try {
            val msm = context.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
                ?: return null
            msm.getActiveSessions(StrictMediaNotificationListener.getComponentName(context))
        } catch (_: SecurityException) {
            null
        } catch (e: Exception) {
            Log.w(TAG, "getActiveSessions failed: ${e.javaClass.simpleName}")
            null
        }
    }

    internal fun syncCollegeMusicPassPlaybackWithSessionQuery(
        context: Context,
        querySessions: () -> List<ObservedMediaSession>,
        nowWallMs: Long = System.currentTimeMillis(),
        nowElapsedMs: Long = SystemClock.elapsedRealtime()
    ): CollegeMusicPassManager.DailyCollegeMusicPass {
        val sessions = try {
            querySessions()
        } catch (_: SecurityException) {
            return syncCollegeMusicPassPlaybackFromSessions(
                context = context,
                sessions = emptyList(),
                detectionAvailable = false,
                nowWallMs = nowWallMs,
                nowElapsedMs = nowElapsedMs
            )
        }
        return syncCollegeMusicPassPlaybackFromSessions(
            context = context,
            sessions = sessions,
            detectionAvailable = true,
            nowWallMs = nowWallMs,
            nowElapsedMs = nowElapsedMs
        )
    }

    internal fun syncCollegeMusicPassPlaybackFromSessions(
        context: Context,
        sessions: List<ObservedMediaSession>,
        detectionAvailable: Boolean = true,
        nowWallMs: Long = System.currentTimeMillis(),
        nowElapsedMs: Long = SystemClock.elapsedRealtime()
    ): CollegeMusicPassManager.DailyCollegeMusicPass {
        val currentPass = CollegeMusicPassManager.getOrRolloverTodayPass(context, nowWallMs, nowElapsedMs)

        if (!detectionAvailable) {
            return CollegeMusicPassManager.onPlaybackDetectionUpdated(
                context = context,
                detectionState = CollegeMusicPassManager.PlaybackDetectionState.DETECTION_UNAVAILABLE,
                activePackage = null,
                nowWallMs = nowWallMs,
                nowElapsedMs = nowElapsedMs
            )
        }

        if (currentPass.state != CollegeMusicPassManager.PassState.MUSIC_UNLOCKED) {
            return CollegeMusicPassManager.onPlaybackDetectionUpdated(
                context = context,
                detectionState = CollegeMusicPassManager.defaultPlaybackStateFor(currentPass.state, false),
                activePackage = null,
                nowWallMs = nowWallMs,
                nowElapsedMs = nowElapsedMs
            )
        }

        val higherLock = runCatching {
            ExamProtectionManager.isSuspended(context) || FamilyModeManager.isFamilyModeActive(context)
        }.getOrDefault(false)
        if (higherLock) {
            return CollegeMusicPassManager.onPlaybackDetectionUpdated(
                context = context,
                detectionState = CollegeMusicPassManager.PlaybackDetectionState.PAUSED,
                activePackage = null,
                nowWallMs = nowWallMs,
                nowElapsedMs = nowElapsedMs
            )
        }

        val allowedSessions = sessions.filter { it.packageName in currentPass.allowedMusicPackages }
        val playingSessions = allowedSessions.filter { session ->
            if (mapAndroidPlaybackState(session.playbackState) != CollegeMusicPassManager.PlaybackDetectionState.PLAYING) {
                return@filter false
            }
            val policy = MediaRestrictionPolicyEngine.evaluateLivePackage(context, session.packageName, "PLAYING")
            !policy.isBlockedOrExpired && policy.authorizationSource == "COLLEGE_MUSIC_PASS"
        }

        // Resolve a single canonical playback state across all allowed sessions so overlapping
        // active sessions (e.g., Spotify + Samsung Music) can never double-count elapsed time.
        val (resolvedState, resolvedPkg) = when {
            playingSessions.isNotEmpty() -> {
                val chosen = playingSessions.firstOrNull { it.packageName == currentPass.activePlaybackPackage }
                    ?: playingSessions.first()
                CollegeMusicPassManager.PlaybackDetectionState.PLAYING to chosen.packageName
            }
            else -> {
                val buffering = allowedSessions.filter {
                    mapAndroidPlaybackState(it.playbackState) == CollegeMusicPassManager.PlaybackDetectionState.BUFFERING
                }
                val paused = allowedSessions.filter {
                    mapAndroidPlaybackState(it.playbackState) == CollegeMusicPassManager.PlaybackDetectionState.PAUSED
                }
                val stopped = allowedSessions.filter {
                    mapAndroidPlaybackState(it.playbackState) == CollegeMusicPassManager.PlaybackDetectionState.STOPPED
                }
                when {
                    buffering.isNotEmpty() -> {
                        val chosen = buffering.firstOrNull { it.packageName == currentPass.activePlaybackPackage }
                            ?: buffering.first()
                        CollegeMusicPassManager.PlaybackDetectionState.BUFFERING to chosen.packageName
                    }
                    paused.isNotEmpty() -> {
                        val chosen = paused.firstOrNull { it.packageName == currentPass.activePlaybackPackage }
                            ?: paused.first()
                        CollegeMusicPassManager.PlaybackDetectionState.PAUSED to chosen.packageName
                    }
                    stopped.isNotEmpty() -> {
                        val chosen = stopped.firstOrNull { it.packageName == currentPass.activePlaybackPackage }
                            ?: stopped.first()
                        CollegeMusicPassManager.PlaybackDetectionState.STOPPED to chosen.packageName
                    }
                    else -> CollegeMusicPassManager.PlaybackDetectionState.NO_PLAYBACK to null
                }
            }
        }

        return CollegeMusicPassManager.onPlaybackDetectionUpdated(
            context = context,
            detectionState = resolvedState,
            activePackage = resolvedPkg,
            nowWallMs = nowWallMs,
            nowElapsedMs = nowElapsedMs
        )
    }

    private fun syncCollegeMusicPassPlayback(
        context: Context,
        controllers: List<MediaController>,
        detectionAvailable: Boolean = true
    ) {
        collegePassRecheck?.let { worker.removeCallbacks(it) }
        collegePassRecheck = null

        val nowWall = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        val observed = controllers.map { ctrl ->
            ObservedMediaSession(
                packageName = ctrl.packageName,
                playbackState = ctrl.playbackState?.state ?: PlaybackState.STATE_NONE
            )
        }
        val updated = syncCollegeMusicPassPlaybackFromSessions(
            context = context,
            sessions = observed,
            detectionAvailable = detectionAvailable,
            nowWallMs = nowWall,
            nowElapsedMs = nowElapsed
        )

        if (
            updated.state == CollegeMusicPassManager.PassState.MUSIC_UNLOCKED &&
            updated.playbackState == CollegeMusicPassManager.PlaybackDetectionState.PLAYING &&
            updated.isAudioActivelyPlaying
        ) {
            val remSec = updated.remainingSeconds(nowElapsed)
            val delayMs = if (remSec <= 0L) 250L else minOf(remSec, 5L) * 1000L
            val runnable = Runnable {
                collegePassRecheck = null
                val latest = queryActiveControllersOrNull(context)
                if (latest == null) {
                    syncCollegeMusicPassPlayback(context, emptyList(), detectionAvailable = false)
                } else {
                    syncCollegeMusicPassPlayback(context, latest, detectionAvailable = true)
                }
            }
            collegePassRecheck = runnable
            worker.postDelayed(runnable, delayMs)
        }
    }

    private fun detach(token: MediaSession.Token) {
        subscriptions.remove(token)?.let { runCatching { it.controller.unregisterCallback(it.callback) } }
        rechecks.remove(token)?.let { worker.removeCallbacks(it) }
        enforcer.forget(token)
    }

    fun onListenerDisconnected() {
        if (!workerDelegate.isInitialized()) return
        worker.post {
            collegePassRecheck?.let { worker.removeCallbacks(it) }
            collegePassRecheck = null
            subscriptions.keys.toList().forEach { detach(it) }
            enforcer.clear()
        }
    }

    private fun enforce(context: Context, controller: MediaController) {
        if (ExamProtectionManager.isSuspended(context) || FamilyModeManager.isFamilyModeActive(context)) return
        val pkg = controller.packageName
        val token = controller.sessionToken
        rechecks.remove(token)?.let { worker.removeCallbacks(it) }
        try {
            val authorized = pkg != context.packageName &&
                (isMonitoredPlaybackPackage(pkg) || pkg in MediaRestrictionPolicyEngine.BROWSER_MEDIA_PACKAGES) &&
                mayControlPackageSession(context, pkg)
            val pbState = controller.playbackState?.state ?: PlaybackState.STATE_NONE
            val isPlaying = MediaRestrictionPolicyEngine.isPlaybackStateActive(pbState)
            val mediaPolicy = if (authorized) {
                MediaRestrictionPolicyEngine.evaluateLivePackage(
                    context,
                    pkg,
                    if (isPlaying) "PLAYING" else "PAUSED"
                )
            } else null
            val decision = if (authorized) evaluatePackageRestriction(context, pkg) else null
            val shouldBlock = (decision?.isRestricted == true) || (mediaPolicy?.isBlockedOrExpired == true)

            var collegePassRecheckMs: Long? = null
            val mappedCollegeState = mapAndroidPlaybackState(pbState)
            if (!shouldBlock && mediaPolicy?.authorizationSource == "COLLEGE_MUSIC_PASS") {
                val allKnownControllers = (subscriptions.values.map { it.controller } + controller).distinctBy { it.sessionToken }
                syncCollegeMusicPassPlayback(context, allKnownControllers, detectionAvailable = true)
                val nowElapsed = SystemClock.elapsedRealtime()
                val updatedPass = CollegeMusicPassManager.getOrRolloverTodayPass(context, System.currentTimeMillis(), nowElapsed)
                if (
                    mappedCollegeState == CollegeMusicPassManager.PlaybackDetectionState.PLAYING &&
                    updatedPass.state == CollegeMusicPassManager.PassState.MUSIC_UNLOCKED &&
                    updatedPass.isAudioActivelyPlaying
                ) {
                    val remSec = updatedPass.remainingSeconds(nowElapsed)
                    collegePassRecheckMs = if (remSec <= 0L) 250L else minOf(remSec, 5L) * 1000L
                }
            } else if (shouldBlock) {
                val existing = CollegeMusicPassManager.getOrRolloverTodayPass(context)
                if (existing.isAudioActivelyPlaying && existing.activePlaybackPackage == pkg) {
                    CollegeMusicPassManager.onPlaybackDetectionUpdated(
                        context = context,
                        detectionState = CollegeMusicPassManager.PlaybackDetectionState.PAUSED,
                        activePackage = pkg
                    )
                }
            }

            val player = object : RestrictedPlaybackEnforcer.Player {
                override val identity: Any = token
                override val packageName = pkg
                override val state: Int get() = controller.playbackState?.state ?: PlaybackState.STATE_NONE
                override val canStop: Boolean get() = ((controller.playbackState?.actions ?: 0L) and PlaybackState.ACTION_STOP) != 0L
                override fun pause() { controller.transportControls.pause() }
                override fun stop() { controller.transportControls.stop() }
                override fun pauseButton() {
                    controller.dispatchMediaButtonEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE))
                    controller.dispatchMediaButtonEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE))
                }
            }
            val result = enforcer.enforce(player, SystemClock.elapsedRealtime(), shouldBlock)
            if (decision != null && result.status !in setOf("NOT_RESTRICTED", "IDLE")) {
                report(context, decision, result.status)
                if (mediaPolicy != null) {
                    MediaRestrictionPolicyEngine.recordAndReportMediaEvent(context, mediaPolicy, result.status)
                }
            } else if (result.status == "NOT_RESTRICTED") {
                cancelNotification(context, pkg)
            }
            if (shouldBlock && (result.status == "STILL_PLAYING" || result.status == "PAUSE_REQUESTED" || result.status == "STOP_REQUESTED")) {
                try {
                    val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                            .setAudioAttributes(
                                AudioAttributes.Builder()
                                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                    .build()
                            )
                            .setAcceptsDelayedFocusGain(false)
                            .build()
                        am?.requestAudioFocus(req)
                    } else {
                        @Suppress("DEPRECATION")
                        am?.requestAudioFocus(null, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                    }
                    am?.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE))
                    am?.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE))
                } catch (_: Throwable) {}
            }
            val nextDelay = result.recheckAfterMs
                ?: collegePassRecheckMs
                ?: if (shouldBlock && result.status == "STILL_PLAYING") 1000L else null
            nextDelay?.let { delay ->
                val check = Runnable { rechecks.remove(token); enforce(context, controller) }
                rechecks[token] = check
                worker.postDelayed(check, delay)
            }
        } catch (error: Exception) {
            lastStatus[pkg] = "CONTROL_UNAVAILABLE"
            Log.w(TAG, "Media control unavailable for selected target: ${error.javaClass.simpleName}")
        }
    }

    fun checkAndEnforceMusicRestrictions(context: Context, triggerReason: String = "routine") {
        if (!checkQueued.compareAndSet(false, true)) return
        val app = context.applicationContext
        worker.post {
            checkQueued.set(false)
            if (!isMediaSessionControlAvailable(app)) {
                subscriptions.keys.toList().forEach { detach(it) }
                syncCollegeMusicPassPlayback(app, emptyList(), detectionAvailable = false)
                return@post
            }
            val controllers = queryActiveControllersOrNull(app)
            if (controllers == null) {
                subscriptions.keys.toList().forEach { detach(it) }
                syncCollegeMusicPassPlayback(app, emptyList(), detectionAvailable = false)
                return@post
            }
            reconcile(app, controllers)
        }
    }

    /** Enforces deterministic audio/video pause across audio focus, active media sessions, and broadcasts. */
    fun pauseRestrictedPlayback(context: Context, packageName: String = "") {
        if (WakeUpPlaybackService.isPlaybackActive()) return
        val app = context.applicationContext

        // 1. Forcibly acquire audio focus and dispatch media pause key to silence audio across the OS
        try {
            val am = app.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val focusReq = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setAcceptsDelayedFocusGain(false)
                    .build()
                am?.requestAudioFocus(focusReq)
            } else {
                @Suppress("DEPRECATION")
                am?.requestAudioFocus(null, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            }
            am?.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE))
            am?.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE))
        } catch (_: Throwable) {}

        // 2. Synchronously pause all active MediaControllers
        try {
            val controllers = StrictMediaNotificationListener.getActiveMediaControllers(app)
            for (controller in controllers) {
                val cPkg = controller.packageName
                if (cPkg == app.packageName) continue
                try {
                    controller.transportControls.pause()
                    controller.dispatchMediaButtonEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE))
                    controller.dispatchMediaButtonEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE))
                    if (((controller.playbackState?.actions ?: 0L) and PlaybackState.ACTION_STOP) != 0L) {
                        controller.transportControls.stop()
                    }
                } catch (_: Throwable) {}
            }
        } catch (_: Throwable) {}

        // 3. Send media button broadcast fallback to targeted packages
        val targetsToSend = if (packageName.isNotBlank()) {
            setOf(packageName)
        } else {
            MONITORED_MUSIC_PACKAGES + MediaRestrictionPolicyEngine.VIDEO_AND_OTT_PACKAGES + MediaRestrictionPolicyEngine.MUSIC_PACKAGES
        }
        for (targetPkg in targetsToSend) {
            runCatching {
                for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                    app.sendBroadcast(
                        Intent(Intent.ACTION_MEDIA_BUTTON)
                            .setPackage(targetPkg)
                            .putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(action, KeyEvent.KEYCODE_MEDIA_PAUSE))
                    )
                }
            }
        }

        // 4. Trigger reconciliation in worker
        checkAndEnforceMusicRestrictions(app, "popup_direct")
    }

    fun onTargetAppForegrounded(context: Context, foregroundPkg: String) {
        if (isMonitoredPlaybackPackage(foregroundPkg) || foregroundPkg in MediaRestrictionPolicyEngine.BROWSER_MEDIA_PACKAGES) {
            checkAndEnforceMusicRestrictions(context, "foreground")
        }
    }

    fun onTargetAppBackgrounded(context: Context, backgroundedPkg: String) {
        if (isMonitoredPlaybackPackage(backgroundedPkg) || backgroundedPkg in MediaRestrictionPolicyEngine.BROWSER_MEDIA_PACKAGES) {
            checkAndEnforceMusicRestrictions(context, "background")
        }
    }

    fun onRestrictionStateChanged(context: Context, reason: String) {
        checkAndEnforceMusicRestrictions(context, reason)
    }

    fun onMusicAppNotificationPosted(context: Context, packageName: String) {
        if (isMonitoredPlaybackPackage(packageName) || packageName in MediaRestrictionPolicyEngine.BROWSER_MEDIA_PACKAGES) {
            checkAndEnforceMusicRestrictions(context, "notification")
        }
    }

    fun onMusicAppNotificationRemoved(context: Context, packageName: String) {
        if (isMonitoredPlaybackPackage(packageName) || packageName in MediaRestrictionPolicyEngine.BROWSER_MEDIA_PACKAGES) {
            checkAndEnforceMusicRestrictions(context, "notification_removed")
        }
    }

    private fun notificationId(pkg: String) = 9300 + (pkg.hashCode() and 0xffff)

    private fun cancelNotification(context: Context, pkg: String) {
        lastStatus.remove(pkg)
        (context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager)?.cancel(notificationId(pkg))
    }

    private fun report(context: Context, decision: DisciplineScoringRules.RestrictionDecision, status: String) {
        if (lastStatus[decision.packageName] == status) return
        lastStatus[decision.packageName] = status
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (Build.VERSION.SDK_INT >= 26 && manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Restricted playback", NotificationManager.IMPORTANCE_DEFAULT)
            )
        }
        val detail = when (status) {
            "PAUSED" -> "Playback is paused."
            "MEDIA_ACCESS_REQUIRED" -> "Enable Media & Notification Access in StrictRoutines to control this app's background playback."
            "STILL_PLAYING", "CONTROL_FAILED" -> "The player has not confirmed it stopped. Background playback could not be stopped."
            "STATE_UNAVAILABLE" -> "The player did not report its playback state; pause could not be verified."
            else -> "Requesting playback pause…"
        }
        val intent = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val pending = PendingIntent.getActivity(
            context,
            notificationId(decision.packageName),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val message = "$detail Current score: ${decision.dailyScore}; required: ${decision.requiredScore}."
        runCatching {
            manager.notify(
                notificationId(decision.packageName),
                NotificationCompat.Builder(context, CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_launcher)
                    .setContentTitle("StrictBot • ${decision.appName}")
                    .setContentText(message)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(message))
                    .setContentIntent(pending)
                    .setOnlyAlertOnce(true)
                    .setAutoCancel(true)
                    .build()
            )
        }
    }
}
