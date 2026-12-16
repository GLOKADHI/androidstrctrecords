@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import android.graphics.Color
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * STRICTRECORDS — COLLEGE-VERIFIED MUSIC PASS
 *
 * Separate from Travel Mode.
 * Grants exactly ONE shared 120-minute (7,200-second) daily music allowance per local calendar day
 * when the user is physically verified inside the registered college geofence.
 *
 * - Shared across all configured music apps (Spotify + YouTube Music, etc.).
 * - Consumes time ONLY while actively authorized.
 * - Pauses & locks when leaving college, GPS loss after grace, or higher-priority restriction.
 * - Resets at midnight (new local calendar day) with no rollover; requires fresh college verification.
 */
object CollegeMusicPassManager {
    private const val PREFS_NAME = "strict_college_music_pass_v1"
    private const val KEY_PASS_JSON = "daily_pass_json"
    private const val KEY_HISTORY_JSON = "pass_history_json"
    private const val KEY_MAX_CANONICAL_DATE = "max_canonical_date_iso"

    const val DAILY_ALLOWANCE_SECONDS: Long = 120L * 60L // 120 minutes shared
    const val DEFAULT_GPS_GRACE_SECONDS: Long = 90L

    val DEFAULT_MUSIC_PACKAGES = setOf(
        "com.spotify.music",
        "com.sec.android.app.music",
        "com.google.android.apps.youtube.music"
    )

    enum class PassState {
        INACTIVE,
        LOCATION_CHECKING,
        COLLEGE_VERIFIED,
        MUSIC_UNLOCKED,
        LOCATION_UNCERTAIN,
        OUTSIDE_COLLEGE,
        MUSIC_PAUSED,
        DAILY_ALLOWANCE_EXHAUSTED,
        EXPIRED
    }

    enum class PlaybackDetectionState {
        NO_ELIGIBLE_MODE,
        READY,
        NO_PLAYBACK,
        PLAYING,
        PAUSED,
        BUFFERING,
        STOPPED,
        LOCATION_UNVERIFIED,
        DETECTION_UNAVAILABLE,
        ALLOWANCE_EXHAUSTED
    }

    internal fun defaultPlaybackStateFor(
        state: PassState,
        isAudioActivelyPlaying: Boolean
    ): PlaybackDetectionState = when (state) {
        PassState.DAILY_ALLOWANCE_EXHAUSTED -> PlaybackDetectionState.ALLOWANCE_EXHAUSTED
        PassState.MUSIC_UNLOCKED -> if (isAudioActivelyPlaying) PlaybackDetectionState.PLAYING else PlaybackDetectionState.READY
        PassState.LOCATION_CHECKING,
        PassState.LOCATION_UNCERTAIN,
        PassState.OUTSIDE_COLLEGE -> PlaybackDetectionState.LOCATION_UNVERIFIED
        PassState.MUSIC_PAUSED -> PlaybackDetectionState.PAUSED
        PassState.COLLEGE_VERIFIED -> PlaybackDetectionState.READY
        PassState.INACTIVE,
        PassState.EXPIRED -> PlaybackDetectionState.NO_ELIGIBLE_MODE
    }

    data class DailyCollegeMusicPass(
        val dateIso: String,
        val childUid: String = "",
        val collegePlaceId: String = "",
        val dailyAllowanceSeconds: Long = DAILY_ALLOWANCE_SECONDS,
        val usedSeconds: Long = 0L,
        val state: PassState = PassState.INACTIVE,
        val activeSinceElapsedMs: Long = 0L,
        val isAudioActivelyPlaying: Boolean = false,
        val activePlaybackPackage: String = "",
        val firstActivatedAtMs: Long = 0L,
        val latestVerifiedAtMs: Long = 0L,
        val gpsUncertainSinceElapsedMs: Long = 0L,
        val pauseReason: String = "",
        val allowedMusicPackages: Set<String> = DEFAULT_MUSIC_PACKAGES,
        val playbackState: PlaybackDetectionState = defaultPlaybackStateFor(state, isAudioActivelyPlaying),
        val lastTransitionWallMs: Long = 0L,
        val lastPersistedWallMs: Long = 0L
    ) {
        fun effectiveUsedSeconds(nowElapsedMs: Long): Long {
            val runningDelta = if (
                state == PassState.MUSIC_UNLOCKED &&
                isAudioActivelyPlaying &&
                playbackState == PlaybackDetectionState.PLAYING &&
                activeSinceElapsedMs > 0L &&
                nowElapsedMs > activeSinceElapsedMs
            ) {
                (nowElapsedMs - activeSinceElapsedMs) / 1000L
            } else {
                0L
            }
            return (usedSeconds + runningDelta).coerceIn(0L, dailyAllowanceSeconds)
        }

        fun remainingSeconds(nowElapsedMs: Long): Long =
            (dailyAllowanceSeconds - effectiveUsedSeconds(nowElapsedMs)).coerceAtLeast(0L)

        fun toJson(): JSONObject = JSONObject().apply {
            put("date_iso", dateIso)
            put("child_uid", childUid)
            put("college_place_id", collegePlaceId)
            put("daily_allowance_seconds", dailyAllowanceSeconds)
            put("used_seconds", usedSeconds)
            put("state", state.name)
            put("active_since_elapsed_ms", activeSinceElapsedMs)
            put("is_audio_actively_playing", isAudioActivelyPlaying)
            put("active_playback_package", activePlaybackPackage)
            put("first_activated_at_ms", firstActivatedAtMs)
            put("latest_verified_at_ms", latestVerifiedAtMs)
            put("gps_uncertain_since_elapsed_ms", gpsUncertainSinceElapsedMs)
            put("pause_reason", pauseReason)
            put("allowed_music_packages", JSONArray(allowedMusicPackages.toList()))
            put("playback_state", playbackState.name)
            put("last_transition_wall_ms", lastTransitionWallMs)
            put("last_persisted_wall_ms", lastPersistedWallMs)
        }

        companion object {
            fun fromJson(obj: JSONObject?): DailyCollegeMusicPass? {
                if (obj == null) return null
                val dateIso = obj.optString("date_iso").trim()
                if (dateIso.isBlank()) return null
                val pkgs = mutableSetOf<String>()
                obj.optJSONArray("allowed_music_packages")?.let { arr ->
                    for (i in 0 until arr.length()) arr.optString(i).takeIf { it.isNotBlank() }?.let(pkgs::add)
                }
                val parsedState = runCatching { PassState.valueOf(obj.optString("state")) }.getOrDefault(PassState.INACTIVE)
                val parsedPlaying = obj.optBoolean("is_audio_actively_playing", false)
                val parsedPlaybackState = obj.optString("playback_state", "")
                    .takeIf { it.isNotBlank() }
                    ?.let { raw -> runCatching { PlaybackDetectionState.valueOf(raw) }.getOrNull() }
                    ?: defaultPlaybackStateFor(parsedState, parsedPlaying)
                return DailyCollegeMusicPass(
                    dateIso = dateIso,
                    childUid = obj.optString("child_uid", ""),
                    collegePlaceId = obj.optString("college_place_id", ""),
                    dailyAllowanceSeconds = obj.optLong("daily_allowance_seconds", DAILY_ALLOWANCE_SECONDS),
                    usedSeconds = obj.optLong("used_seconds", 0L).coerceAtLeast(0L),
                    state = parsedState,
                    activeSinceElapsedMs = obj.optLong("active_since_elapsed_ms", 0L),
                    isAudioActivelyPlaying = parsedPlaying,
                    activePlaybackPackage = obj.optString("active_playback_package", ""),
                    firstActivatedAtMs = obj.optLong("first_activated_at_ms", 0L),
                    latestVerifiedAtMs = obj.optLong("latest_verified_at_ms", 0L),
                    gpsUncertainSinceElapsedMs = obj.optLong("gps_uncertain_since_elapsed_ms", 0L),
                    pauseReason = obj.optString("pause_reason", ""),
                    allowedMusicPackages = if (pkgs.isEmpty()) DEFAULT_MUSIC_PACKAGES else (pkgs + DEFAULT_MUSIC_PACKAGES),
                    playbackState = parsedPlaybackState,
                    lastTransitionWallMs = obj.optLong("last_transition_wall_ms", 0L).coerceAtLeast(0L),
                    lastPersistedWallMs = obj.optLong("last_persisted_wall_ms", 0L).coerceAtLeast(0L)
                )
            }
        }
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun localDateIso(nowWallMs: Long = System.currentTimeMillis()): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        sdf.timeZone = TimeZone.getTimeZone("Asia/Kolkata")
        return sdf.format(Date(nowWallMs))
    }

    /**
     * Loads today's pass, automatically performing idempotent midnight rollover when canonical
     * Asia/Kolkata date advances. Protects against backward device-clock manipulation by
     * enforcing a monotonic max canonical date.
     */
    fun getOrRolloverTodayPass(
        context: Context,
        nowWallMs: Long = System.currentTimeMillis(),
        nowElapsedMs: Long = android.os.SystemClock.elapsedRealtime(),
        serverDateIso: String? = null
    ): DailyCollegeMusicPass {
        val candidateDate = serverDateIso?.takeIf { it.matches(Regex("\\d{4}-\\d{2}-\\d{2}")) }
            ?: localDateIso(nowWallMs)
        val maxSeen = prefs(context).getString(KEY_MAX_CANONICAL_DATE, "").orEmpty()
        val today = if (maxSeen.isNotBlank() && candidateDate < maxSeen) maxSeen else candidateDate
        if (today != maxSeen) {
            prefs(context).edit().putString(KEY_MAX_CANONICAL_DATE, today).apply()
        }

        val raw = prefs(context).getString(KEY_PASS_JSON, null)
        val existing = DailyCollegeMusicPass.fromJson(raw?.let { runCatching { JSONObject(it) }.getOrNull() })

        if (existing == null) {
            val fresh = DailyCollegeMusicPass(
                dateIso = today,
                playbackState = PlaybackDetectionState.NO_ELIGIBLE_MODE,
                lastTransitionWallMs = nowWallMs,
                lastPersistedWallMs = nowWallMs
            )
            savePass(context, fresh)
            return fresh
        }

        if (existing.dateIso != today) {
            // Archive previous day's pass as EXPIRED and start a fresh 120-minute INACTIVE pass
            val archived = existing.copy(
                usedSeconds = existing.effectiveUsedSeconds(nowElapsedMs),
                state = PassState.EXPIRED,
                isAudioActivelyPlaying = false,
                activePlaybackPackage = "",
                activeSinceElapsedMs = 0L,
                playbackState = PlaybackDetectionState.NO_ELIGIBLE_MODE,
                lastTransitionWallMs = nowWallMs,
                lastPersistedWallMs = nowWallMs
            )
            archivePass(context, archived)
            val fresh = DailyCollegeMusicPass(
                dateIso = today,
                childUid = existing.childUid,
                collegePlaceId = existing.collegePlaceId,
                allowedMusicPackages = existing.allowedMusicPackages,
                playbackState = PlaybackDetectionState.NO_ELIGIBLE_MODE,
                lastTransitionWallMs = nowWallMs,
                lastPersistedWallMs = nowWallMs
            )
            savePass(context, fresh)
            return fresh
        }

        // Device reboot guard: monotonic clock restarted below persisted activeSinceElapsedMs.
        // Preserve usedSeconds strictly (never reset before midnight), and clear stale anchor.
        if (existing.activeSinceElapsedMs > 0L && nowElapsedMs < existing.activeSinceElapsedMs) {
            val recovered = existing.copy(
                isAudioActivelyPlaying = false,
                activeSinceElapsedMs = 0L,
                playbackState = if (existing.state == PassState.MUSIC_UNLOCKED) {
                    PlaybackDetectionState.PAUSED
                } else {
                    defaultPlaybackStateFor(existing.state, false)
                },
                lastTransitionWallMs = nowWallMs,
                lastPersistedWallMs = nowWallMs
            )
            savePass(context, recovered)
            return recovered
        }

        // Check if active pass has exhausted its 120-minute shared allowance
        if (existing.state == PassState.MUSIC_UNLOCKED && existing.remainingSeconds(nowElapsedMs) <= 0L) {
            val exhausted = existing.copy(
                usedSeconds = existing.dailyAllowanceSeconds,
                state = PassState.DAILY_ALLOWANCE_EXHAUSTED,
                isAudioActivelyPlaying = false,
                activePlaybackPackage = "",
                activeSinceElapsedMs = 0L,
                playbackState = PlaybackDetectionState.ALLOWANCE_EXHAUSTED,
                pauseReason = "120-minute daily allowance exhausted",
                lastTransitionWallMs = nowWallMs,
                lastPersistedWallMs = nowWallMs
            )
            savePass(context, exhausted)
            return exhausted
        }
        return existing
    }

    private fun savePass(context: Context, pass: DailyCollegeMusicPass) {
        prefs(context).edit().putString(KEY_PASS_JSON, pass.toJson().toString()).apply()
    }

    private fun archivePass(context: Context, pass: DailyCollegeMusicPass) {
        val raw = prefs(context).getString(KEY_HISTORY_JSON, "[]").orEmpty()
        val arr = runCatching { JSONArray(raw) }.getOrDefault(JSONArray())
        val list = mutableListOf<DailyCollegeMusicPass>()
        for (i in 0 until arr.length()) {
            arr.optJSONObject(i)?.let { DailyCollegeMusicPass.fromJson(it) }?.let(list::add)
        }
        val filtered = list.filterNot { it.dateIso == pass.dateIso } + pass
        val out = JSONArray()
        filtered.takeLast(30).forEach { out.put(it.toJson()) }
        prefs(context).edit().putString(KEY_HISTORY_JSON, out.toString()).apply()
    }

    /**
     * Activates or resumes the shared 120-minute pass ONLY after genuine college geofence verification
     * and when no higher-priority restriction (Emergency, Strict Session, Exam, Family Mode) is active.
     */
    fun onCollegeLocationVerified(
        context: Context,
        collegePlaceId: String,
        childUid: String = "",
        higherPriorityRestrictionActive: Boolean = false,
        nowWallMs: Long = System.currentTimeMillis(),
        nowElapsedMs: Long = android.os.SystemClock.elapsedRealtime()
    ): DailyCollegeMusicPass {
        val current = getOrRolloverTodayPass(context, nowWallMs, nowElapsedMs)
        val used = current.effectiveUsedSeconds(nowElapsedMs)
        if (used >= current.dailyAllowanceSeconds) {
            val exhausted = current.copy(
                usedSeconds = current.dailyAllowanceSeconds,
                state = PassState.DAILY_ALLOWANCE_EXHAUSTED,
                isAudioActivelyPlaying = false,
                activePlaybackPackage = "",
                activeSinceElapsedMs = 0L,
                playbackState = PlaybackDetectionState.ALLOWANCE_EXHAUSTED,
                pauseReason = "120-minute daily allowance exhausted",
                lastTransitionWallMs = nowWallMs,
                lastPersistedWallMs = nowWallMs
            )
            savePass(context, exhausted)
            return exhausted
        }
        if (higherPriorityRestrictionActive) {
            val paused = current.copy(
                usedSeconds = used,
                state = PassState.MUSIC_PAUSED,
                isAudioActivelyPlaying = false,
                activePlaybackPackage = "",
                activeSinceElapsedMs = 0L,
                playbackState = PlaybackDetectionState.PAUSED,
                pauseReason = "Blocked by higher-priority restriction",
                lastTransitionWallMs = nowWallMs,
                lastPersistedWallMs = nowWallMs
            )
            savePass(context, paused)
            return paused
        }
        val nextPlaybackState = if (current.isAudioActivelyPlaying && current.playbackState == PlaybackDetectionState.PLAYING) {
            PlaybackDetectionState.PLAYING
        } else {
            PlaybackDetectionState.READY
        }
        val stateChanged = current.state != PassState.MUSIC_UNLOCKED || current.playbackState != nextPlaybackState
        val unlocked = current.copy(
            childUid = childUid.ifBlank { current.childUid },
            collegePlaceId = collegePlaceId.ifBlank { current.collegePlaceId },
            usedSeconds = used,
            state = PassState.MUSIC_UNLOCKED,
            // Do NOT start consuming minutes merely because college was verified;
            // wait until an authorized music app actually starts playing audio.
            activeSinceElapsedMs = if (nextPlaybackState == PlaybackDetectionState.PLAYING) nowElapsedMs else 0L,
            isAudioActivelyPlaying = nextPlaybackState == PlaybackDetectionState.PLAYING,
            playbackState = nextPlaybackState,
            firstActivatedAtMs = if (current.firstActivatedAtMs > 0L) current.firstActivatedAtMs else nowWallMs,
            latestVerifiedAtMs = nowWallMs,
            gpsUncertainSinceElapsedMs = 0L,
            pauseReason = "",
            lastTransitionWallMs = if (stateChanged) nowWallMs else current.lastTransitionWallMs,
            lastPersistedWallMs = nowWallMs
        )
        savePass(context, unlocked)
        return unlocked
    }

    fun onMusicPlaybackStarted(
        context: Context,
        packageName: String,
        nowWallMs: Long = System.currentTimeMillis(),
        nowElapsedMs: Long = android.os.SystemClock.elapsedRealtime()
    ): DailyCollegeMusicPass {
        val current = getOrRolloverTodayPass(context, nowWallMs, nowElapsedMs)
        if (current.state != PassState.MUSIC_UNLOCKED || packageName !in current.allowedMusicPackages) {
            return current
        }
        val (newUsed, newActiveSince) = if (
            current.isAudioActivelyPlaying &&
            current.playbackState == PlaybackDetectionState.PLAYING &&
            current.activeSinceElapsedMs > 0L &&
            nowElapsedMs >= current.activeSinceElapsedMs
        ) {
            val deltaMs = nowElapsedMs - current.activeSinceElapsedMs
            val wholeSec = deltaMs / 1000L
            if (wholeSec == 0L && current.activePlaybackPackage == packageName) {
                return current
            }
            val updatedUsed = (current.usedSeconds + wholeSec).coerceIn(0L, current.dailyAllowanceSeconds)
            val advancedAnchor = current.activeSinceElapsedMs + (wholeSec * 1000L)
            updatedUsed to advancedAnchor
        } else {
            val used = current.effectiveUsedSeconds(nowElapsedMs)
            used to nowElapsedMs
        }

        if (newUsed >= current.dailyAllowanceSeconds) {
            val exhausted = current.copy(
                usedSeconds = current.dailyAllowanceSeconds,
                state = PassState.DAILY_ALLOWANCE_EXHAUSTED,
                isAudioActivelyPlaying = false,
                activePlaybackPackage = "",
                activeSinceElapsedMs = 0L,
                playbackState = PlaybackDetectionState.ALLOWANCE_EXHAUSTED,
                pauseReason = "120-minute daily allowance exhausted",
                lastTransitionWallMs = nowWallMs,
                lastPersistedWallMs = nowWallMs
            )
            savePass(context, exhausted)
            return exhausted
        }

        val transitioned = !current.isAudioActivelyPlaying ||
            current.playbackState != PlaybackDetectionState.PLAYING ||
            current.activePlaybackPackage != packageName
        val playing = current.copy(
            usedSeconds = newUsed,
            isAudioActivelyPlaying = true,
            activePlaybackPackage = packageName,
            activeSinceElapsedMs = newActiveSince,
            playbackState = PlaybackDetectionState.PLAYING,
            lastTransitionWallMs = if (transitioned) nowWallMs else current.lastTransitionWallMs,
            lastPersistedWallMs = nowWallMs
        )
        savePass(context, playing)
        return playing
    }

    fun onMusicPlaybackPaused(
        context: Context,
        nowWallMs: Long = System.currentTimeMillis(),
        nowElapsedMs: Long = android.os.SystemClock.elapsedRealtime()
    ): DailyCollegeMusicPass {
        val current = getOrRolloverTodayPass(context, nowWallMs, nowElapsedMs)
        if (
            !current.isAudioActivelyPlaying &&
            current.activeSinceElapsedMs == 0L &&
            current.activePlaybackPackage.isEmpty() &&
            current.playbackState == PlaybackDetectionState.PAUSED
        ) {
            return current
        }
        val used = current.effectiveUsedSeconds(nowElapsedMs)
        val exhausted = used >= current.dailyAllowanceSeconds
        val targetPlaybackState = when {
            exhausted -> PlaybackDetectionState.ALLOWANCE_EXHAUSTED
            current.state == PassState.MUSIC_UNLOCKED -> PlaybackDetectionState.PAUSED
            else -> defaultPlaybackStateFor(current.state, false)
        }
        val transitioned = current.isAudioActivelyPlaying || current.playbackState != targetPlaybackState
        val paused = current.copy(
            usedSeconds = used,
            state = if (exhausted) PassState.DAILY_ALLOWANCE_EXHAUSTED else current.state,
            isAudioActivelyPlaying = false,
            activePlaybackPackage = if (exhausted) "" else current.activePlaybackPackage,
            activeSinceElapsedMs = 0L,
            playbackState = targetPlaybackState,
            pauseReason = if (exhausted) "120-minute daily allowance exhausted" else current.pauseReason,
            lastTransitionWallMs = if (transitioned) nowWallMs else current.lastTransitionWallMs,
            lastPersistedWallMs = nowWallMs
        )
        savePass(context, paused)
        return paused
    }

    /**
     * Authoritative playback detection state transition for the College Music Pass FSM.
     * Ensures ONLY confirmed PLAYING audio consumes monotonic allowance time;
     * BUFFERING, PAUSED, STOPPED, NO_PLAYBACK, LOCATION_UNVERIFIED, and DETECTION_UNAVAILABLE
     * immediately pause accounting and never charge unverified or buffered time.
     */
    fun onPlaybackDetectionUpdated(
        context: Context,
        detectionState: PlaybackDetectionState,
        activePackage: String? = null,
        nowWallMs: Long = System.currentTimeMillis(),
        nowElapsedMs: Long = android.os.SystemClock.elapsedRealtime()
    ): DailyCollegeMusicPass {
        val current = getOrRolloverTodayPass(context, nowWallMs, nowElapsedMs)
        val pkg = activePackage.orEmpty().trim()
        val allowedPkg = pkg.takeIf { it in current.allowedMusicPackages }.orEmpty()

        val settledUsed = current.effectiveUsedSeconds(nowElapsedMs)
        if (current.state == PassState.DAILY_ALLOWANCE_EXHAUSTED || settledUsed >= current.dailyAllowanceSeconds) {
            val exhausted = current.copy(
                usedSeconds = current.dailyAllowanceSeconds,
                state = PassState.DAILY_ALLOWANCE_EXHAUSTED,
                isAudioActivelyPlaying = false,
                activePlaybackPackage = "",
                activeSinceElapsedMs = 0L,
                playbackState = PlaybackDetectionState.ALLOWANCE_EXHAUSTED,
                pauseReason = "120-minute daily allowance exhausted",
                lastTransitionWallMs = if (current.playbackState != PlaybackDetectionState.ALLOWANCE_EXHAUSTED) nowWallMs else current.lastTransitionWallMs,
                lastPersistedWallMs = nowWallMs
            )
            savePass(context, exhausted)
            return exhausted
        }

        if (current.state != PassState.MUSIC_UNLOCKED) {
            val nonUnlockedPlaybackState = if (detectionState == PlaybackDetectionState.DETECTION_UNAVAILABLE) {
                PlaybackDetectionState.DETECTION_UNAVAILABLE
            } else {
                defaultPlaybackStateFor(current.state, false)
            }
            if (
                !current.isAudioActivelyPlaying &&
                current.activeSinceElapsedMs == 0L &&
                current.playbackState == nonUnlockedPlaybackState &&
                current.activePlaybackPackage.isEmpty()
            ) {
                return current
            }
            val updated = current.copy(
                usedSeconds = settledUsed,
                isAudioActivelyPlaying = false,
                activePlaybackPackage = "",
                activeSinceElapsedMs = 0L,
                playbackState = nonUnlockedPlaybackState,
                lastTransitionWallMs = if (current.playbackState != nonUnlockedPlaybackState || current.isAudioActivelyPlaying) nowWallMs else current.lastTransitionWallMs,
                lastPersistedWallMs = nowWallMs
            )
            savePass(context, updated)
            return updated
        }

        if (detectionState == PlaybackDetectionState.PLAYING) {
            return if (allowedPkg.isNotEmpty()) {
                onMusicPlaybackStarted(context, allowedPkg, nowWallMs, nowElapsedMs)
            } else {
                onPlaybackDetectionUpdated(context, PlaybackDetectionState.NO_PLAYBACK, null, nowWallMs, nowElapsedMs)
            }
        }

        val targetPackage = when (detectionState) {
            PlaybackDetectionState.PAUSED -> allowedPkg.ifEmpty { current.activePlaybackPackage }
            PlaybackDetectionState.BUFFERING,
            PlaybackDetectionState.STOPPED -> allowedPkg
            else -> ""
        }
        val transitioned = current.isAudioActivelyPlaying ||
            current.playbackState != detectionState ||
            current.activePlaybackPackage != targetPackage
        if (!transitioned && current.activeSinceElapsedMs == 0L && settledUsed == current.usedSeconds) {
            return current
        }
        val pausedOrIdle = current.copy(
            usedSeconds = settledUsed,
            isAudioActivelyPlaying = false,
            activePlaybackPackage = targetPackage,
            activeSinceElapsedMs = 0L,
            playbackState = detectionState,
            lastTransitionWallMs = if (transitioned) nowWallMs else current.lastTransitionWallMs,
            lastPersistedWallMs = nowWallMs
        )
        savePass(context, pausedOrIdle)
        return pausedOrIdle
    }

    /**
     * Authoritative playback tick for the College Music Pass.
     * Consumes allowance ONLY when all conditions hold:
     * 1. Today's pass is MUSIC_UNLOCKED (college location verified & authorized)
     * 2. Remaining allowance > 0
     * 3. Configured music app (Spotify, YouTube Music, etc.) is actively playing audio
     */
    fun tickPlayback(
        context: Context,
        isPlaying: Boolean,
        activePackage: String?,
        nowWallMs: Long = System.currentTimeMillis(),
        nowElapsedMs: Long = android.os.SystemClock.elapsedRealtime()
    ): DailyCollegeMusicPass {
        val current = getOrRolloverTodayPass(context, nowWallMs, nowElapsedMs)
        val pkg = activePackage.orEmpty().trim()
        val canConsume = current.state == PassState.MUSIC_UNLOCKED &&
            current.remainingSeconds(nowElapsedMs) > 0L &&
            isPlaying &&
            pkg in current.allowedMusicPackages
        return if (canConsume) {
            onMusicPlaybackStarted(context, pkg, nowWallMs, nowElapsedMs)
        } else if (current.isAudioActivelyPlaying || current.activeSinceElapsedMs > 0L) {
            val pausedState = if (pkg in current.allowedMusicPackages) {
                PlaybackDetectionState.PAUSED
            } else {
                PlaybackDetectionState.NO_PLAYBACK
            }
            onPlaybackDetectionUpdated(context, pausedState, pkg.ifBlank { null }, nowWallMs, nowElapsedMs)
        } else if (current.state == PassState.MUSIC_UNLOCKED && pkg in current.allowedMusicPackages) {
            onPlaybackDetectionUpdated(context, PlaybackDetectionState.PAUSED, pkg, nowWallMs, nowElapsedMs)
        } else {
            current
        }
    }

    /**
     * Pauses accounting and locks music when the user leaves college or a higher-priority
     * restriction activates. Preserves remaining allowance without charging paused time.
     */
    fun pausePass(
        context: Context,
        reason: String,
        newState: PassState = PassState.MUSIC_PAUSED,
        nowWallMs: Long = System.currentTimeMillis(),
        nowElapsedMs: Long = android.os.SystemClock.elapsedRealtime()
    ): DailyCollegeMusicPass {
        val current = getOrRolloverTodayPass(context, nowWallMs, nowElapsedMs)
        val used = current.effectiveUsedSeconds(nowElapsedMs)
        val finalState = if (used >= current.dailyAllowanceSeconds) PassState.DAILY_ALLOWANCE_EXHAUSTED else newState
        val finalPlaybackState = defaultPlaybackStateFor(finalState, false)
        val paused = current.copy(
            usedSeconds = used,
            state = finalState,
            isAudioActivelyPlaying = false,
            activePlaybackPackage = "",
            activeSinceElapsedMs = 0L,
            playbackState = finalPlaybackState,
            pauseReason = reason,
            lastTransitionWallMs = nowWallMs,
            lastPersistedWallMs = nowWallMs
        )
        savePass(context, paused)
        return paused
    }

    fun onGpsLost(
        context: Context,
        graceSeconds: Long = DEFAULT_GPS_GRACE_SECONDS,
        nowWallMs: Long = System.currentTimeMillis(),
        nowElapsedMs: Long = android.os.SystemClock.elapsedRealtime()
    ): DailyCollegeMusicPass {
        val current = getOrRolloverTodayPass(context, nowWallMs, nowElapsedMs)
        if (current.state != PassState.MUSIC_UNLOCKED && current.state != PassState.LOCATION_UNCERTAIN) {
            return current
        }
        val uncertainStart = if (current.gpsUncertainSinceElapsedMs > 0L) current.gpsUncertainSinceElapsedMs else nowElapsedMs
        val elapsedUncertainSec = ((nowElapsedMs - uncertainStart) / 1000L).coerceAtLeast(0L)
        if (elapsedUncertainSec < graceSeconds) {
            val grace = current.copy(
                gpsUncertainSinceElapsedMs = uncertainStart,
                lastPersistedWallMs = nowWallMs
            )
            savePass(context, grace)
            return grace
        }
        return pausePass(
            context = context,
            reason = "Location verification unavailable after grace period",
            newState = PassState.LOCATION_UNCERTAIN,
            nowWallMs = nowWallMs,
            nowElapsedMs = nowElapsedMs
        )
    }

    fun isPackageUnlockedByCollegePass(
        context: Context,
        packageName: String,
        higherPriorityRestrictionActive: Boolean = false,
        nowWallMs: Long = System.currentTimeMillis(),
        nowElapsedMs: Long = android.os.SystemClock.elapsedRealtime()
    ): Boolean {
        if (higherPriorityRestrictionActive) return false
        val pass = getOrRolloverTodayPass(context, nowWallMs, nowElapsedMs)
        if (packageName !in pass.allowedMusicPackages) return false
        return pass.state == PassState.MUSIC_UNLOCKED && pass.remainingSeconds(nowElapsedMs) > 0L
    }

    fun formatDurationHms(totalSeconds: Long): String {
        val s = totalSeconds.coerceAtLeast(0L)
        val h = s / 3600L
        val m = (s % 3600L) / 60L
        val sec = s % 60L
        return String.format(Locale.US, "%02d:%02d:%02d", h, m, sec)
    }

    fun displayNameForMusicPackage(packageName: String): String = when (packageName.trim()) {
        "com.spotify.music", "com.spotify.lite" -> "Spotify"
        "com.sec.android.app.music" -> "Samsung Music"
        "com.google.android.apps.youtube.music" -> "YouTube Music"
        "com.gaana" -> "Gaana"
        "com.jio.media.jiobeats" -> "JioSaavn"
        "com.amazon.mp3" -> "Amazon Music"
        "com.apple.android.music" -> "Apple Music"
        "com.wynk.music" -> "Wynk Music"
        "com.soundcloud.android" -> "SoundCloud"
        else -> ""
    }

    fun formatPlaybackStatusLine(
        pass: DailyCollegeMusicPass,
        nowElapsedMs: Long = android.os.SystemClock.elapsedRealtime()
    ): String {
        val remStr = formatDurationHms(pass.remainingSeconds(nowElapsedMs))
        val appLabel = displayNameForMusicPackage(pass.activePlaybackPackage)
        return when (pass.playbackState) {
            PlaybackDetectionState.PLAYING -> {
                if (appLabel.isNotEmpty()) "$appLabel · Playing · Timer running"
                else "Playing · Timer running"
            }
            PlaybackDetectionState.PAUSED -> {
                if (appLabel.isNotEmpty()) "$appLabel · Paused · Timer paused"
                else "Paused · Timer paused"
            }
            PlaybackDetectionState.BUFFERING -> {
                if (appLabel.isNotEmpty()) "$appLabel · Buffering · Timer paused"
                else "Buffering · Timer paused"
            }
            PlaybackDetectionState.STOPPED -> {
                if (appLabel.isNotEmpty()) "$appLabel · Stopped · Timer paused"
                else "Stopped · Timer paused"
            }
            PlaybackDetectionState.DETECTION_UNAVAILABLE ->
                "Detection Unavailable · Timer paused"
            PlaybackDetectionState.LOCATION_UNVERIFIED ->
                "Location Unverified · Timer paused"
            PlaybackDetectionState.ALLOWANCE_EXHAUSTED ->
                "Allowance Exhausted · 00:00:00 remaining"
            PlaybackDetectionState.NO_PLAYBACK,
            PlaybackDetectionState.READY,
            PlaybackDetectionState.NO_ELIGIBLE_MODE ->
                "No active playback · $remStr remaining"
        }
    }

    fun buildCollegeMusicPassCard(
        context: Context,
        onCheckLocation: () -> Unit
    ): LinearLayout {
        val p = EverydayTropicalTheme.palette(context)
        val nowElapsed = android.os.SystemClock.elapsedRealtime()
        val pass = getOrRolloverTodayPass(context, System.currentTimeMillis(), nowElapsed)
        val remStr = formatDurationHms(pass.remainingSeconds(nowElapsed))
        val usedMin = pass.effectiveUsedSeconds(nowElapsed) / 60L

        val card = TropicalDesignComponents.standardCard(
            context = context,
            paddingDp = 15f,
            cornerDp = 18f,
            bottomMarginDp = 12f
        )
        val statusLine = formatPlaybackStatusLine(pass, nowElapsed)
        val (badge, tone, desc) = when (pass.state) {
            PassState.MUSIC_UNLOCKED -> Triple(
                "COLLEGE VERIFIED",
                StrictRecordsDesignSystem.StatusTone.SUCCESS,
                "$remStr remaining\n$statusLine\nUsed today: ${usedMin}m · Daily allowance: 120m\nAllowed: Spotify · Samsung Music · YouTube Music"
            )
            PassState.LOCATION_UNCERTAIN, PassState.MUSIC_PAUSED, PassState.OUTSIDE_COLLEGE -> Triple(
                "MUSIC PAUSED",
                StrictRecordsDesignSystem.StatusTone.WARNING,
                "Location verification unavailable or paused.\nRemaining allowance: $remStr"
            )
            PassState.DAILY_ALLOWANCE_EXHAUSTED -> Triple(
                "ALLOWANCE COMPLETED",
                StrictRecordsDesignSystem.StatusTone.NEUTRAL,
                "Today's 120-minute College Music Pass allowance has been used. Normal restrictions restored."
            )
            else -> Triple(
                "COLLEGE MUSIC PASS",
                StrictRecordsDesignSystem.StatusTone.INFO,
                "Verify your registered college location to unlock today's shared 120-minute music allowance."
            )
        }
        card.addView(StrictRecordsDesignSystem.srStatusBadge(context, badge, tone))
        card.addView(TextView(context).apply {
            text = desc
            textSize = 12.5f
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(p.textPrimary))
            val pad = (10 * context.resources.displayMetrics.density).toInt()
            setPadding(0, pad, 0, pad)
        })
        if (pass.state != PassState.DAILY_ALLOWANCE_EXHAUSTED) {
            card.addView(
                StrictRecordsDesignSystem.srButton(
                    context = context,
                    label = "Check College Location",
                    variant = StrictRecordsDesignSystem.ButtonVariant.SECONDARY,
                    onClick = onCheckLocation
                ).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                }
            )
        }
        return card
    }

    fun getPassHistory(context: Context): List<DailyCollegeMusicPass> {
        val raw = prefs(context).getString(KEY_HISTORY_JSON, "[]").orEmpty()
        val arr = runCatching { JSONArray(raw) }.getOrDefault(JSONArray())
        val out = mutableListOf<DailyCollegeMusicPass>()
        for (i in 0 until arr.length()) {
            arr.optJSONObject(i)?.let { DailyCollegeMusicPass.fromJson(it) }?.let(out::add)
        }
        return out
    }

    fun nextMidnightResetLabel(nowWallMs: Long = System.currentTimeMillis()): String {
        val tz = TimeZone.getTimeZone("Asia/Kolkata")
        val cal = java.util.Calendar.getInstance(tz).apply {
            timeInMillis = nowWallMs
            add(java.util.Calendar.DAY_OF_YEAR, 1)
            set(java.util.Calendar.HOUR_OF_DAY, 0)
            set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        val fmt = SimpleDateFormat("dd MMM, 00:00 'IST'", Locale.US).apply { timeZone = tz }
        return fmt.format(cal.time)
    }

    fun scheduleNextMidnightReset(context: Context, nowWallMs: Long = System.currentTimeMillis()) {
        val tz = TimeZone.getTimeZone("Asia/Kolkata")
        val nextMidnight = java.util.Calendar.getInstance(tz).apply {
            timeInMillis = nowWallMs
            add(java.util.Calendar.DAY_OF_YEAR, 1)
            set(java.util.Calendar.HOUR_OF_DAY, 0)
            set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 5)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        val delayMs = (nextMidnight.timeInMillis - nowWallMs).coerceAtLeast(60_000L)
        val req = androidx.work.OneTimeWorkRequestBuilder<CollegePassMidnightResetWorker>()
            .setInitialDelay(delayMs, java.util.concurrent.TimeUnit.MILLISECONDS)
            .build()
        runCatching {
            androidx.work.WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                "sr_college_music_pass_midnight_reset",
                androidx.work.ExistingWorkPolicy.REPLACE,
                req
            )
        }
    }

    class CollegePassMidnightResetWorker(
        appContext: Context,
        params: androidx.work.WorkerParameters
    ) : androidx.work.Worker(appContext, params) {
        override fun doWork(): Result {
            getOrRolloverTodayPass(applicationContext)
            scheduleNextMidnightReset(applicationContext)
            return Result.success()
        }
    }

    internal fun resetForTesting(context: Context) {
        prefs(context).edit().clear().commit()
    }
}
