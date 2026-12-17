@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.Activity
import android.app.AlertDialog
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import java.lang.ref.WeakReference
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

data class CollegeAttendanceSession(
    val sessionId: String,
    val attendanceDate: String,
    val placeId: String,
    val placeName: String,
    val startedAtMs: Long,
    val endedAtMs: Long? = null,
    val status: String = CollegeCheckpointManager.STATUS_ACTIVE,
    val gpsState: String = CollegeCheckpointManager.GPS_AUTHORIZED,
    val lastCheckpointIndex: Int = 1,
    val nextCheckpointDueMs: Long = 0L,
    val pauseStartedAtMs: Long? = null,
    val totalPausedMs: Long = 0L,
    val timezoneId: String = "Asia/Kolkata",
    val lastSyncedAtMs: Long = 0L,
    val updatedAtMs: Long = 0L
)

data class CollegeAttendanceCheckpoint(
    val checkpointId: String,
    val sessionId: String,
    val checkpointIndex: Int,
    val windowStartMs: Long,
    val dueAtMs: Long,
    val status: String = CollegeCheckpointManager.CP_OPEN,
    val evidenceId: String = "",
    val pointsAwarded: Int = 0,
    val submittedAtMs: Long? = null,
    val closedAtMs: Long? = null,
    val lastSyncedAtMs: Long = 0L,
    val updatedAtMs: Long = 0L
)

/**
 * Rolling 60-minute College Attendance Checkpoint state machine & UI/Notification coordinator.
 *
 * Invariants:
 * - Anchored at actual verified college arrival (`started_at_ms`), NOT fixed clock hours.
 * - Deterministic checkpoint IDs: `COL_CHK_<sessionId>_<index02d>` + `UNIQUE(session_id, checkpoint_index)`.
 * - Zero points awarded merely because an hourly timer elapsed (`points_awarded = 0`); points require
 *   actual evidence submission and server/validator approval.
 * - Respects `VerifiedPlacesManager` no-background-GPS policy (zero `ACCESS_BACKGROUND_LOCATION`,
 *   zero continuous background GPS polling).
 * - Foreground uses compact in-app dialog; background uses standard notification with `PendingIntent.getActivity`
 *   targeting `MainActivity` (zero background `startActivity()`, zero `setFullScreenIntent()`,
 *   zero `StrictBotReminderPopup` overlay).
 */
object CollegeCheckpointManager {

    const val CHECKPOINT_INTERVAL_MS: Long = 3_600_000L // 60 minutes

    const val STATUS_ACTIVE = "ACTIVE"
    const val STATUS_PAUSED_GPS_SUSPENDED = "PAUSED_GPS_SUSPENDED"
    const val STATUS_COMPLETED = "COMPLETED"
    const val STATUS_EXPIRED = "EXPIRED"

    const val GPS_AUTHORIZED = "AUTHORIZED"
    const val GPS_SUSPENDED = "SUSPENDED"

    const val CP_OPEN = "OPEN"
    const val CP_SUBMITTED = "SUBMITTED"
    const val CP_APPROVED = "APPROVED"
    const val CP_REJECTED = "REJECTED"
    const val CP_MISSED_EXPIRED = "MISSED_EXPIRED"
    const val CP_SUPERSEDED = "SUPERSEDED"

    private const val PREFS_NAME = "strictrecords_college_checkpoint_v1"
    private const val KEY_PAUSE_REASON = "pause_reason"
    private const val KEY_LAST_NOTIFIED_CP = "last_notified_boundary_cp"
    private const val KEY_PENDING_FG_PROMPT_CP = "pending_fg_prompt_cp"
    private const val MAX_RECONCILE_STEPS = 24

    data class GpsEvaluationResult(
        val authorized: Boolean,
        val reason: String,
        val isBriefJitter: Boolean = false
    )

    data class CollegeSessionUiSnapshot(
        val hasActiveSession: Boolean,
        val session: CollegeAttendanceSession?,
        val currentCheckpoint: CollegeAttendanceCheckpoint?,
        val checkpoints: List<CollegeAttendanceCheckpoint>,
        val completedCount: Int,
        val missedCount: Int,
        val remainingMs: Long,
        val formattedCountdown: String,
        val pendingEvidenceState: String,
        val placeId: String,
        val placeName: String,
        val statusLabel: String,
        val gpsState: String,
        val lastSyncedAtMs: Long
    )

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun buildSessionId(attendanceDate: String, sequence: Int): String {
        val compactDate = attendanceDate.replace("-", "").take(8).ifBlank { "00000000" }
        return String.format(Locale.US, "COL_SES_%s_%02d", compactDate, sequence.coerceAtLeast(1))
    }

    fun buildCheckpointId(sessionId: String, checkpointIndex: Int): String {
        return String.format(Locale.US, "COL_CHK_%s_%02d", sessionId, checkpointIndex.coerceAtLeast(1))
    }

    fun formatCountdownMmSs(remainingMs: Long): String {
        val totalSec = (remainingMs.coerceAtLeast(0L) + 999L) / 1000L
        val h = totalSec / 3600L
        val m = (totalSec % 3600L) / 60L
        val s = totalSec % 60L
        return if (h > 0L) {
            String.format(Locale.US, "%02d:%02d:%02d", h, m, s)
        } else {
            String.format(Locale.US, "%02d:%02d", m, s)
        }
    }

    fun remainingTimeMs(
        session: CollegeAttendanceSession?,
        checkpoint: CollegeAttendanceCheckpoint?,
        nowMs: Long = System.currentTimeMillis()
    ): Long {
        if (session == null || checkpoint == null) return 0L
        if (session.status == STATUS_COMPLETED || session.status == STATUS_EXPIRED) return 0L
        if (checkpoint.status != CP_OPEN) return 0L
        val effectiveNow = if (session.status == STATUS_PAUSED_GPS_SUSPENDED) {
            session.pauseStartedAtMs ?: nowMs
        } else {
            nowMs
        }
        return (checkpoint.dueAtMs - effectiveNow).coerceAtLeast(0L)
    }

    private fun resolveAttendanceDate(db: StrictRecordsLocalDb, nowMs: Long, timezoneId: String): String {
        val tz = runCatching { TimeZone.getTimeZone(timezoneId.ifBlank { db.scheduleTimezone() }) }
            .getOrDefault(TimeZone.getTimeZone("Asia/Kolkata"))
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = tz }
        return fmt.format(Date(nowMs))
    }

    /**
     * Starts a rolling hourly college attendance session anchored at verified college arrival,
     * or returns/reconciles the existing open session for the day without duplicating checkpoints.
     */
    fun startOrResumeSession(
        context: Context,
        placeId: String,
        placeName: String,
        attendanceDate: String? = null,
        timezoneId: String? = null,
        nowMs: Long = System.currentTimeMillis(),
        triggerSync: Boolean = true
    ): CollegeSessionUiSnapshot {
        val app = context.applicationContext
        AppForegroundTracker.ensureRegistered(app)
        val db = StrictRecordsLocalDb.getInstance(app)
        val resolvedTz = timezoneId?.takeIf { it.isNotBlank() } ?: db.scheduleTimezone()
        val resolvedDate = attendanceDate?.takeIf { it.isNotBlank() } ?: resolveAttendanceDate(db, nowMs, resolvedTz)

        var createdNewSession = false
        var activeSession: CollegeAttendanceSession? = null
        var openCheckpoint: CollegeAttendanceCheckpoint? = null

        db.runCollegeCheckpointTransaction {
            val existing = db.getActiveCollegeAttendanceSession(resolvedDate)
            if (existing != null) {
                activeSession = if (existing.placeName.isBlank() && placeName.isNotBlank()) {
                    existing.copy(placeName = placeName, updatedAtMs = nowMs).also {
                        db.upsertCollegeAttendanceSession(it)
                    }
                } else {
                    existing
                }
                openCheckpoint = db.getOpenCollegeCheckpoint(existing.sessionId)
            } else {
                val seq = db.getNextCollegeSessionSequence(resolvedDate)
                val sessionId = buildSessionId(resolvedDate, seq)
                val dueAtMs = nowMs + CHECKPOINT_INTERVAL_MS
                val newSession = CollegeAttendanceSession(
                    sessionId = sessionId,
                    attendanceDate = resolvedDate,
                    placeId = placeId,
                    placeName = placeName,
                    startedAtMs = nowMs,
                    endedAtMs = null,
                    status = STATUS_ACTIVE,
                    gpsState = GPS_AUTHORIZED,
                    lastCheckpointIndex = 1,
                    nextCheckpointDueMs = dueAtMs,
                    pauseStartedAtMs = null,
                    totalPausedMs = 0L,
                    timezoneId = resolvedTz,
                    lastSyncedAtMs = 0L,
                    updatedAtMs = nowMs
                )
                val cp1 = CollegeAttendanceCheckpoint(
                    checkpointId = buildCheckpointId(sessionId, 1),
                    sessionId = sessionId,
                    checkpointIndex = 1,
                    windowStartMs = nowMs,
                    dueAtMs = dueAtMs,
                    status = CP_OPEN,
                    evidenceId = "",
                    pointsAwarded = 0,
                    submittedAtMs = null,
                    closedAtMs = null,
                    lastSyncedAtMs = 0L,
                    updatedAtMs = nowMs
                )
                db.upsertCollegeAttendanceSession(newSession)
                db.insertCollegeAttendanceCheckpointIfAbsent(cp1)
                activeSession = newSession
                openCheckpoint = cp1
                createdNewSession = true
            }
        }

        val session = activeSession!!
        if (!createdNewSession) {
            if (session.status == STATUS_PAUSED_GPS_SUSPENDED) {
                // Explicit foreground verification at college recovers a GPS-suspended session.
                updateGpsState(
                    context = app,
                    sessionId = session.sessionId,
                    authorized = true,
                    reason = "FOREGROUND_COLLEGE_REVERIFIED",
                    isBriefJitter = false,
                    nowMs = nowMs,
                    triggerSync = triggerSync
                )
            }
            return reconcile(
                context = app,
                nowMs = nowMs,
                triggerNotifications = false,
                evaluateGps = false
            ) ?: getStatusSnapshot(app, resolvedDate, nowMs)
        }

        prefs(app).edit().remove(KEY_PAUSE_REASON).apply()
        runCatching {
            WakeUpAlarmReceiver.cancelHourlyNotifications(app)
            WakeUpAlarmReceiver.scheduleHourlyWindows(app, forceRebuild = true)
        }
        openCheckpoint?.let { cp ->
            CollegeCheckpointScheduler.scheduleForSession(app, session, cp, nowMs)
        }
        if (triggerSync) {
            openCheckpoint?.let { cp ->
                CollegeAttendanceManager.startCollegeSessionRemote(app, session, cp)
            }
        }
        return getStatusSnapshot(app, resolvedDate, nowMs)
    }

    /**
     * Completes the current open checkpoint (preserving all prior checkpoint history) and opens
     * the next 60-minute interval ONLY if the session remains ACTIVE and GPS is AUTHORIZED.
     * Never awards points merely because the timer elapsed (points remain 0 until evidence approval).
     */
    fun completeCheckpoint(
        context: Context,
        sessionId: String? = null,
        checkpointId: String? = null,
        evidenceId: String = "",
        submissionStatus: String = CP_SUBMITTED,
        approvedPoints: Int = 0,
        nowMs: Long = System.currentTimeMillis(),
        triggerSync: Boolean = true
    ): CollegeSessionUiSnapshot {
        val app = context.applicationContext
        val db = StrictRecordsLocalDb.getInstance(app)
        val normalizedStatus = submissionStatus.uppercase(Locale.US).takeIf {
            it in setOf(CP_SUBMITTED, CP_APPROVED, CP_REJECTED)
        } ?: CP_SUBMITTED
        val awarded = if (normalizedStatus == CP_APPROVED) maxOf(0, approvedPoints) else 0

        var closedCheckpoint: CollegeAttendanceCheckpoint? = null
        var openedNextCheckpoint: CollegeAttendanceCheckpoint? = null
        var updatedSession: CollegeAttendanceSession? = null

        db.runCollegeCheckpointTransaction {
            val targetCp = when {
                !checkpointId.isNullOrBlank() -> db.getCollegeCheckpointById(checkpointId)
                !sessionId.isNullOrBlank() -> db.getOpenCollegeCheckpoint(sessionId)
                else -> db.getActiveCollegeAttendanceSession()?.let { db.getOpenCollegeCheckpoint(it.sessionId) }
            } ?: return@runCollegeCheckpointTransaction

            val session = db.getCollegeAttendanceSessionById(targetCp.sessionId)
                ?: return@runCollegeCheckpointTransaction

            if (targetCp.status != CP_OPEN) {
                updatedSession = session
                return@runCollegeCheckpointTransaction
            }

            val closed = targetCp.copy(
                status = normalizedStatus,
                evidenceId = evidenceId.ifBlank { targetCp.evidenceId },
                pointsAwarded = awarded,
                submittedAtMs = targetCp.submittedAtMs ?: nowMs,
                closedAtMs = nowMs,
                updatedAtMs = nowMs
            )
            db.upsertCollegeAttendanceCheckpoint(closed)
            closedCheckpoint = closed

            val canOpenNext = session.status == STATUS_ACTIVE &&
                session.gpsState == GPS_AUTHORIZED &&
                session.endedAtMs == null

            if (canOpenNext) {
                val nextIndex = maxOf(session.lastCheckpointIndex, closed.checkpointIndex) + 1
                val nextDueMs = nowMs + CHECKPOINT_INTERVAL_MS
                val nextCp = CollegeAttendanceCheckpoint(
                    checkpointId = buildCheckpointId(session.sessionId, nextIndex),
                    sessionId = session.sessionId,
                    checkpointIndex = nextIndex,
                    windowStartMs = nowMs,
                    dueAtMs = nextDueMs,
                    status = CP_OPEN,
                    evidenceId = "",
                    pointsAwarded = 0,
                    submittedAtMs = null,
                    closedAtMs = null,
                    lastSyncedAtMs = 0L,
                    updatedAtMs = nowMs
                )
                db.insertCollegeAttendanceCheckpointIfAbsent(nextCp)
                val persistedNext = db.getCollegeCheckpointById(nextCp.checkpointId) ?: nextCp
                openedNextCheckpoint = persistedNext
                updatedSession = session.copy(
                    lastCheckpointIndex = persistedNext.checkpointIndex,
                    nextCheckpointDueMs = persistedNext.dueAtMs,
                    updatedAtMs = nowMs
                ).also { db.upsertCollegeAttendanceSession(it) }
            } else {
                updatedSession = session.copy(
                    nextCheckpointDueMs = 0L,
                    updatedAtMs = nowMs
                ).also { db.upsertCollegeAttendanceSession(it) }
            }
        }

        val session = updatedSession
        if (session != null && closedCheckpoint != null) {
            CollegeCheckpointNotifier.cancelCheckpointNotification(app)
            prefs(app).edit().remove(KEY_PENDING_FG_PROMPT_CP).apply()
            val nextCp = openedNextCheckpoint
            if (nextCp != null) {
                CollegeCheckpointScheduler.scheduleForSession(app, session, nextCp, nowMs)
            } else {
                CollegeCheckpointScheduler.cancelForSession(app, session.sessionId)
            }
            if (triggerSync) {
                CollegeAttendanceManager.completeCollegeCheckpointRemote(
                    context = app,
                    session = session,
                    completedCheckpoint = closedCheckpoint!!,
                    nextCheckpoint = nextCp
                )
            }
        }

        return getStatusSnapshot(app, updatedSession?.attendanceDate, nowMs)
    }

    /**
     * Applies server/validator evidence approval or rejection to an existing checkpoint.
     * Points are strictly non-negative and awarded ONLY on explicit approval.
     */
    fun applyCheckpointApproval(
        context: Context,
        checkpointId: String,
        approved: Boolean,
        pointsAwarded: Int,
        evidenceId: String = "",
        nowMs: Long = System.currentTimeMillis()
    ): CollegeAttendanceCheckpoint? {
        val db = StrictRecordsLocalDb.getInstance(context.applicationContext)
        var updated: CollegeAttendanceCheckpoint? = null
        db.runCollegeCheckpointTransaction {
            val existing = db.getCollegeCheckpointById(checkpointId) ?: return@runCollegeCheckpointTransaction
            val nextStatus = if (approved) CP_APPROVED else CP_REJECTED
            val finalPoints = if (approved) maxOf(0, pointsAwarded) else 0
            val saved = existing.copy(
                status = nextStatus,
                evidenceId = evidenceId.ifBlank { existing.evidenceId },
                pointsAwarded = finalPoints,
                closedAtMs = existing.closedAtMs ?: nowMs,
                updatedAtMs = nowMs
            )
            db.upsertCollegeAttendanceCheckpoint(saved)
            updated = saved
        }
        return updated
    }

    /**
     * Evaluates location authorization without requesting ACCESS_BACKGROUND_LOCATION or
     * running continuous background GPS polling (`VerifiedPlacesManager` policy compliant).
     */
    fun evaluateLocationAuthorization(
        context: Context,
        placeId: String = "",
        nowMs: Long = System.currentTimeMillis()
    ): GpsEvaluationResult {
        val app = context.applicationContext
        if (!VerifiedPlacesManager.hasLocationPermission(app)) {
            return GpsEvaluationResult(
                authorized = false,
                reason = "LOCATION_PERMISSION_REVOKED",
                isBriefJitter = false
            )
        }
        val lm = app.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            ?: return GpsEvaluationResult(
                authorized = true,
                reason = "LOCATION_MANAGER_UNAVAILABLE",
                isBriefJitter = true
            )

        val locationMasterEnabled = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { lm.isLocationEnabled }.getOrDefault(true)
        } else {
            true
        }
        val gpsEnabled = runCatching { lm.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false)
        val netEnabled = runCatching { lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) }.getOrDefault(false)

        if (!locationMasterEnabled || (!gpsEnabled && !netEnabled)) {
            return GpsEvaluationResult(
                authorized = false,
                reason = "LOCATION_PROVIDER_DISABLED",
                isBriefJitter = false
            )
        }

        // Inspect cached last-known fix only (no background location requests).
        val bestFix = listOfNotNull(
            if (gpsEnabled) runCatching { lm.getLastKnownLocation(LocationManager.GPS_PROVIDER) }.getOrNull() else null,
            if (netEnabled) runCatching { lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER) }.getOrNull() else null
        ).filter { loc ->
            val age = nowMs - loc.time
            age in 0L..VerifiedPlacesManager.MAX_FIX_AGE_MS && loc.hasAccuracy()
        }.minByOrNull { it.accuracy }

        if (bestFix == null) {
            // Permission + providers enabled, transient missing cached fix -> brief jitter, do not suspend.
            return GpsEvaluationResult(
                authorized = true,
                reason = "NO_FRESH_CACHED_FIX_BRIEF_JITTER",
                isBriefJitter = true
            )
        }

        val maxAcc = VerifiedPlacesManager.configuredMaxGpsAccuracyMeters(app)
        if (bestFix.accuracy > maxAcc) {
            return GpsEvaluationResult(
                authorized = true,
                reason = "LOW_ACCURACY_BRIEF_JITTER",
                isBriefJitter = true
            )
        }

        val places = VerifiedPlacesManager.getSavedPlaces(app).let { all ->
            if (placeId.isNotBlank()) all.filter { it.placeId == placeId }
            else all.filter { it.category == VerifiedPlacesManager.PlaceCategory.COLLEGE }
        }
        if (places.isNotEmpty()) {
            val eval = VerifiedPlacesManager.evaluateLocation(
                places = places,
                latitude = bestFix.latitude,
                longitude = bestFix.longitude,
                accuracyMeters = bestFix.accuracy.toDouble(),
                permissionDenied = false,
                istHour = 12,
                confirmedByUser = true,
                maxGpsAccuracyMeters = maxAcc
            )
            if (eval.state == VerifiedPlacesManager.LocationState.OUTSIDE_CONFIRMED_PLACE) {
                return GpsEvaluationResult(
                    authorized = false,
                    reason = "OUTSIDE_CONFIRMED_COLLEGE",
                    isBriefJitter = false
                )
            }
        }

        return GpsEvaluationResult(
            authorized = true,
            reason = "AUTHORIZED",
            isBriefJitter = false
        )
    }

    /**
     * Transitions GPS authorization state for an open college attendance session.
     * - Brief jitter (`isBriefJitter = true`) never suspends an active session.
     * - Genuine suspension transitions `ACTIVE -> PAUSED_GPS_SUSPENDED` and pauses checkpoint creation.
     * - Recovery transitions `PAUSED_GPS_SUSPENDED -> ACTIVE`, increments `total_paused_ms`, and
     *   shifts `due_at_ms` forward by the paused duration.
     */
    fun updateGpsState(
        context: Context,
        sessionId: String? = null,
        authorized: Boolean,
        reason: String = "",
        isBriefJitter: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
        triggerSync: Boolean = true
    ): CollegeSessionUiSnapshot {
        val app = context.applicationContext
        if (!authorized && isBriefJitter) {
            return getStatusSnapshot(app, nowMs = nowMs)
        }
        val db = StrictRecordsLocalDb.getInstance(app)
        var modifiedSession: CollegeAttendanceSession? = null
        var openCpAfter: CollegeAttendanceCheckpoint? = null
        var didChange = false

        db.runCollegeCheckpointTransaction {
            val session = if (!sessionId.isNullOrBlank()) {
                db.getCollegeAttendanceSessionById(sessionId)
            } else {
                db.getActiveCollegeAttendanceSession()
            } ?: return@runCollegeCheckpointTransaction

            if (session.status == STATUS_COMPLETED || session.status == STATUS_EXPIRED) {
                modifiedSession = session
                return@runCollegeCheckpointTransaction
            }

            if (!authorized && session.status == STATUS_ACTIVE) {
                val updated = session.copy(
                    status = STATUS_PAUSED_GPS_SUSPENDED,
                    gpsState = GPS_SUSPENDED,
                    pauseStartedAtMs = nowMs,
                    updatedAtMs = nowMs
                )
                db.upsertCollegeAttendanceSession(updated)
                modifiedSession = updated
                didChange = true
            } else if (authorized && session.status == STATUS_PAUSED_GPS_SUSPENDED) {
                val pauseStart = session.pauseStartedAtMs ?: nowMs
                val pausedDelta = (nowMs - pauseStart).coerceAtLeast(0L)
                val newTotalPaused = session.totalPausedMs + pausedDelta
                val openCp = db.getOpenCollegeCheckpoint(session.sessionId)
                val shiftedDueMs = if (openCp != null) {
                    val newDue = openCp.dueAtMs + pausedDelta
                    val shiftedCp = openCp.copy(
                        dueAtMs = newDue,
                        updatedAtMs = nowMs
                    )
                    db.upsertCollegeAttendanceCheckpoint(shiftedCp)
                    openCpAfter = shiftedCp
                    newDue
                } else {
                    if (session.nextCheckpointDueMs > 0L) session.nextCheckpointDueMs + pausedDelta else 0L
                }
                val updated = session.copy(
                    status = STATUS_ACTIVE,
                    gpsState = GPS_AUTHORIZED,
                    pauseStartedAtMs = null,
                    totalPausedMs = newTotalPaused,
                    nextCheckpointDueMs = shiftedDueMs,
                    updatedAtMs = nowMs
                )
                db.upsertCollegeAttendanceSession(updated)
                modifiedSession = updated
                didChange = true
            } else {
                modifiedSession = session
                openCpAfter = db.getOpenCollegeCheckpoint(session.sessionId)
            }
        }

        val session = modifiedSession
        if (didChange && session != null) {
            if (session.status == STATUS_PAUSED_GPS_SUSPENDED) {
                prefs(app).edit().putString(KEY_PAUSE_REASON, reason).apply()
                CollegeCheckpointScheduler.cancelForSession(app, session.sessionId)
                CollegeCheckpointNotifier.cancelCheckpointNotification(app)
            } else if (session.status == STATUS_ACTIVE) {
                prefs(app).edit().remove(KEY_PAUSE_REASON).apply()
                openCpAfter?.let { cp ->
                    CollegeCheckpointScheduler.scheduleForSession(app, session, cp, nowMs)
                }
            }
            if (triggerSync) {
                CollegeAttendanceManager.updateCollegeSessionGpsStateRemote(
                    context = app,
                    session = session,
                    reason = reason
                )
            }
        }

        return getStatusSnapshot(app, session?.attendanceDate, nowMs)
    }

    /**
     * Reconciles open sessions on app resume, worker execution, boot, or clock change:
     * - Marks elapsed open/skipped checkpoint windows as `MISSED_EXPIRED` with `points_awarded = 0`.
     * - Never fabricates submissions or awards points on timer expiry.
     * - Opens at most ONE current active checkpoint if still active & GPS-authorized.
     * - Creates zero checkpoints if the session already ended or day expired.
     */
    fun reconcile(
        context: Context,
        nowMs: Long = System.currentTimeMillis(),
        triggerNotifications: Boolean = true,
        evaluateGps: Boolean = true
    ): CollegeSessionUiSnapshot? {
        val app = context.applicationContext
        if (!CollegeCheckpointScheduler.isUserUnlocked(app)) return null
        val db = StrictRecordsLocalDb.getInstance(app)
        val openSessions = db.getOpenCollegeAttendanceSessions()
        if (openSessions.isEmpty()) return null

        var latestSnapshot: CollegeSessionUiSnapshot? = null

        for (rawSession in openSessions) {
            val todayForSessionTz = resolveAttendanceDate(db, nowMs, rawSession.timezoneId)
            if (rawSession.attendanceDate != todayForSessionTz) {
                endSession(
                    context = app,
                    sessionId = rawSession.sessionId,
                    status = STATUS_EXPIRED,
                    nowMs = nowMs,
                    triggerSync = true
                )
                continue
            }

            var session = rawSession
            if (evaluateGps) {
                val gpsEval = evaluateLocationAuthorization(app, session.placeId, nowMs)
                if (!gpsEval.authorized && !gpsEval.isBriefJitter && session.status == STATUS_ACTIVE) {
                    latestSnapshot = updateGpsState(
                        context = app,
                        sessionId = session.sessionId,
                        authorized = false,
                        reason = gpsEval.reason,
                        isBriefJitter = false,
                        nowMs = nowMs,
                        triggerSync = true
                    )
                    continue
                } else if (gpsEval.authorized && !gpsEval.isBriefJitter && session.status == STATUS_PAUSED_GPS_SUSPENDED) {
                    val savedReason = prefs(app).getString(KEY_PAUSE_REASON, "").orEmpty()
                    if (savedReason != "OUTSIDE_CONFIRMED_COLLEGE") {
                        updateGpsState(
                            context = app,
                            sessionId = session.sessionId,
                            authorized = true,
                            reason = "GPS_AUTHORIZATION_RESTORED",
                            isBriefJitter = false,
                            nowMs = nowMs,
                            triggerSync = true
                        )
                        session = db.getCollegeAttendanceSessionById(session.sessionId) ?: session
                    }
                }
            }

            if (session.status != STATUS_ACTIVE || session.gpsState != GPS_AUTHORIZED) {
                latestSnapshot = getStatusSnapshot(app, session.attendanceDate, nowMs)
                continue
            }

            var boundaryExpiredCp: CollegeAttendanceCheckpoint? = null
            var newlyOpenedCp: CollegeAttendanceCheckpoint? = null
            var currentOpenCp: CollegeAttendanceCheckpoint? = null
            var updatedSession: CollegeAttendanceSession = session

            db.runCollegeCheckpointTransaction {
                val freshSession = db.getCollegeAttendanceSessionById(session.sessionId) ?: return@runCollegeCheckpointTransaction
                if (freshSession.status != STATUS_ACTIVE || freshSession.gpsState != GPS_AUTHORIZED || freshSession.endedAtMs != null) {
                    updatedSession = freshSession
                    return@runCollegeCheckpointTransaction
                }

                val existingOpen = db.getOpenCollegeCheckpoint(freshSession.sessionId)
                if (existingOpen == null) {
                    val existingList = db.getCollegeCheckpointsForSession(freshSession.sessionId)
                    val lastCp = existingList.lastOrNull()
                    val anchorStart = lastCp?.closedAtMs ?: freshSession.startedAtMs
                    var idx = (lastCp?.checkpointIndex ?: 0) + 1
                    var wStart = anchorStart
                    var wEnd = wStart + CHECKPOINT_INTERVAL_MS
                    var steps = 0
                    while (wEnd <= nowMs && steps < MAX_RECONCILE_STEPS) {
                        val skipped = CollegeAttendanceCheckpoint(
                            checkpointId = buildCheckpointId(freshSession.sessionId, idx),
                            sessionId = freshSession.sessionId,
                            checkpointIndex = idx,
                            windowStartMs = wStart,
                            dueAtMs = wEnd,
                            status = CP_MISSED_EXPIRED,
                            evidenceId = "",
                            pointsAwarded = 0,
                            submittedAtMs = null,
                            closedAtMs = wEnd,
                            lastSyncedAtMs = 0L,
                            updatedAtMs = nowMs
                        )
                        db.insertCollegeAttendanceCheckpointIfAbsent(skipped)
                        if (boundaryExpiredCp == null) boundaryExpiredCp = skipped
                        idx++
                        wStart = wEnd
                        wEnd = wStart + CHECKPOINT_INTERVAL_MS
                        steps++
                    }
                    val activeCp = CollegeAttendanceCheckpoint(
                        checkpointId = buildCheckpointId(freshSession.sessionId, idx),
                        sessionId = freshSession.sessionId,
                        checkpointIndex = idx,
                        windowStartMs = wStart,
                        dueAtMs = wEnd,
                        status = CP_OPEN,
                        evidenceId = "",
                        pointsAwarded = 0,
                        submittedAtMs = null,
                        closedAtMs = null,
                        lastSyncedAtMs = 0L,
                        updatedAtMs = nowMs
                    )
                    db.insertCollegeAttendanceCheckpointIfAbsent(activeCp)
                    val persisted = db.getCollegeCheckpointById(activeCp.checkpointId) ?: activeCp
                    newlyOpenedCp = persisted
                    currentOpenCp = persisted
                    updatedSession = freshSession.copy(
                        lastCheckpointIndex = persisted.checkpointIndex,
                        nextCheckpointDueMs = persisted.dueAtMs,
                        updatedAtMs = nowMs
                    ).also { db.upsertCollegeAttendanceSession(it) }
                } else if (nowMs >= existingOpen.dueAtMs) {
                    val missed = existingOpen.copy(
                        status = CP_MISSED_EXPIRED,
                        pointsAwarded = 0,
                        closedAtMs = existingOpen.dueAtMs,
                        updatedAtMs = nowMs
                    )
                    db.upsertCollegeAttendanceCheckpoint(missed)
                    boundaryExpiredCp = missed

                    var idx = maxOf(freshSession.lastCheckpointIndex, existingOpen.checkpointIndex) + 1
                    var wStart = existingOpen.dueAtMs
                    var wEnd = wStart + CHECKPOINT_INTERVAL_MS
                    var steps = 0
                    while (wEnd <= nowMs && steps < MAX_RECONCILE_STEPS) {
                        val intermediate = CollegeAttendanceCheckpoint(
                            checkpointId = buildCheckpointId(freshSession.sessionId, idx),
                            sessionId = freshSession.sessionId,
                            checkpointIndex = idx,
                            windowStartMs = wStart,
                            dueAtMs = wEnd,
                            status = CP_MISSED_EXPIRED,
                            evidenceId = "",
                            pointsAwarded = 0,
                            submittedAtMs = null,
                            closedAtMs = wEnd,
                            lastSyncedAtMs = 0L,
                            updatedAtMs = nowMs
                        )
                        db.insertCollegeAttendanceCheckpointIfAbsent(intermediate)
                        idx++
                        wStart = wEnd
                        wEnd = wStart + CHECKPOINT_INTERVAL_MS
                        steps++
                    }

                    val activeCp = CollegeAttendanceCheckpoint(
                        checkpointId = buildCheckpointId(freshSession.sessionId, idx),
                        sessionId = freshSession.sessionId,
                        checkpointIndex = idx,
                        windowStartMs = wStart,
                        dueAtMs = wEnd,
                        status = CP_OPEN,
                        evidenceId = "",
                        pointsAwarded = 0,
                        submittedAtMs = null,
                        closedAtMs = null,
                        lastSyncedAtMs = 0L,
                        updatedAtMs = nowMs
                    )
                    db.insertCollegeAttendanceCheckpointIfAbsent(activeCp)
                    val persisted = db.getCollegeCheckpointById(activeCp.checkpointId) ?: activeCp
                    newlyOpenedCp = persisted
                    currentOpenCp = persisted
                    updatedSession = freshSession.copy(
                        lastCheckpointIndex = persisted.checkpointIndex,
                        nextCheckpointDueMs = persisted.dueAtMs,
                        updatedAtMs = nowMs
                    ).also { db.upsertCollegeAttendanceSession(it) }
                } else {
                    currentOpenCp = existingOpen
                    updatedSession = freshSession
                }
            }

            currentOpenCp?.let { cp ->
                CollegeCheckpointScheduler.scheduleForSession(app, updatedSession, cp, nowMs)
            }

            val expiredCp = boundaryExpiredCp
            val openedCp = newlyOpenedCp
            if (triggerNotifications && expiredCp != null && openedCp != null) {
                dispatchCheckpointBoundaryPromptOrNotification(
                    context = app,
                    session = updatedSession,
                    expiredCheckpoint = expiredCp,
                    currentCheckpoint = openedCp,
                    nowMs = nowMs
                )
            }

            latestSnapshot = getStatusSnapshot(app, updatedSession.attendanceDate, nowMs)
        }

        return latestSnapshot
    }

    /**
     * Ends an active or paused college attendance session.
     * Cancels scheduled workers/alarms and creates ZERO new checkpoints.
     */
    fun endSession(
        context: Context,
        sessionId: String? = null,
        status: String = STATUS_COMPLETED,
        nowMs: Long = System.currentTimeMillis(),
        triggerSync: Boolean = true
    ): CollegeSessionUiSnapshot {
        val app = context.applicationContext
        val db = StrictRecordsLocalDb.getInstance(app)
        val finalStatus = if (status == STATUS_EXPIRED) STATUS_EXPIRED else STATUS_COMPLETED
        var endedSession: CollegeAttendanceSession? = null

        db.runCollegeCheckpointTransaction {
            val session = if (!sessionId.isNullOrBlank()) {
                db.getCollegeAttendanceSessionById(sessionId)
            } else {
                db.getActiveCollegeAttendanceSession()
            } ?: return@runCollegeCheckpointTransaction

            if (session.status == STATUS_COMPLETED || session.status == STATUS_EXPIRED) {
                endedSession = session
                return@runCollegeCheckpointTransaction
            }

            val openCp = db.getOpenCollegeCheckpoint(session.sessionId)
            if (openCp != null) {
                val cpStatus = if (nowMs >= openCp.dueAtMs) CP_MISSED_EXPIRED else CP_SUPERSEDED
                db.upsertCollegeAttendanceCheckpoint(
                    openCp.copy(
                        status = cpStatus,
                        pointsAwarded = 0,
                        closedAtMs = minOf(nowMs, openCp.dueAtMs),
                        updatedAtMs = nowMs
                    )
                )
            }

            val updated = session.copy(
                status = finalStatus,
                endedAtMs = nowMs,
                nextCheckpointDueMs = 0L,
                pauseStartedAtMs = null,
                updatedAtMs = nowMs
            )
            db.upsertCollegeAttendanceSession(updated)
            endedSession = updated
        }

        endedSession?.let { session ->
            prefs(app).edit().remove(KEY_PAUSE_REASON).remove(KEY_PENDING_FG_PROMPT_CP).apply()
            CollegeCheckpointScheduler.cancelForSession(app, session.sessionId)
            CollegeCheckpointNotifier.cancelCheckpointNotification(app)
            runCatching { WakeUpAlarmReceiver.scheduleHourlyWindows(app, forceRebuild = true) }
            if (triggerSync) {
                CollegeAttendanceManager.endCollegeSessionRemote(app, session)
            }
        }

        return getStatusSnapshot(app, endedSession?.attendanceDate, nowMs)
    }

    private fun dispatchCheckpointBoundaryPromptOrNotification(
        context: Context,
        session: CollegeAttendanceSession,
        expiredCheckpoint: CollegeAttendanceCheckpoint,
        currentCheckpoint: CollegeAttendanceCheckpoint,
        nowMs: Long
    ) {
        val lastNotified = prefs(context).getString(KEY_LAST_NOTIFIED_CP, "").orEmpty()
        if (lastNotified == currentCheckpoint.checkpointId) return
        prefs(context).edit().putString(KEY_LAST_NOTIFIED_CP, currentCheckpoint.checkpointId).apply()

        val title = "College Checkpoint #${currentCheckpoint.checkpointIndex} Open"
        val remText = formatCountdownMmSs(remainingTimeMs(session, currentCheckpoint, nowMs))
        val msg = "Hour #${expiredCheckpoint.checkpointIndex} closed (missed — 0 pts). " +
            "Submit proof for Checkpoint #${currentCheckpoint.checkpointIndex} (${session.placeName.ifBlank { "College" }} · $remText left)."

        if (AppForegroundTracker.isAppInForeground(context)) {
            val fgActivity = AppForegroundTracker.currentForegroundActivity()
            if (fgActivity != null) {
                val snapshot = getStatusSnapshot(context, session.attendanceDate, nowMs)
                Handler(Looper.getMainLooper()).post {
                    if (!fgActivity.isFinishing && !fgActivity.isDestroyed) {
                        CollegeCheckpointPromptDialog.show(
                            activity = fgActivity,
                            snapshot = snapshot,
                            completedOrMissedSummary = "Hour #${expiredCheckpoint.checkpointIndex} ended without submission (0 pts)."
                        )
                    }
                }
                return
            }
        }

        // Background or no active Activity handle: deliver standard notification ONLY
        // (zero background startActivity, zero full-screen intent, zero StrictBotReminderPopup overlay).
        prefs(context).edit().putString(KEY_PENDING_FG_PROMPT_CP, currentCheckpoint.checkpointId).apply()
        CollegeCheckpointNotifier.postCheckpointNotification(
            context = context,
            session = session,
            checkpoint = currentCheckpoint,
            title = title,
            message = msg
        )
    }

    fun getStatusSnapshot(
        context: Context,
        attendanceDate: String? = null,
        nowMs: Long = System.currentTimeMillis()
    ): CollegeSessionUiSnapshot {
        val app = context.applicationContext
        val db = StrictRecordsLocalDb.getInstance(app)
        val targetDate = attendanceDate?.takeIf { it.isNotBlank() } ?: db.nowDate()
        val session = db.getActiveCollegeAttendanceSession(targetDate)
            ?: db.getLatestCollegeAttendanceSessionForDate(targetDate)
        val checkpoints = session?.let { db.getCollegeCheckpointsForSession(it.sessionId) } ?: emptyList()
        val openCp = checkpoints.lastOrNull { it.status == CP_OPEN }
        val completedCount = checkpoints.count { it.status in setOf(CP_SUBMITTED, CP_APPROVED) }
        val missedCount = checkpoints.count { it.status == CP_MISSED_EXPIRED }
        val remMs = remainingTimeMs(session, openCp, nowMs)

        val pendingEvidenceState = resolvePendingEvidenceState(db, checkpoints)
        val isActive = session != null && session.status in setOf(STATUS_ACTIVE, STATUS_PAUSED_GPS_SUSPENDED)
        val statusLabel = session?.status ?: "INACTIVE"
        val gpsState = session?.gpsState ?: GPS_AUTHORIZED

        return CollegeSessionUiSnapshot(
            hasActiveSession = isActive,
            session = session,
            currentCheckpoint = openCp,
            checkpoints = checkpoints,
            completedCount = completedCount,
            missedCount = missedCount,
            remainingMs = remMs,
            formattedCountdown = formatCountdownMmSs(remMs),
            pendingEvidenceState = pendingEvidenceState,
            placeId = session?.placeId.orEmpty(),
            placeName = session?.placeName.orEmpty(),
            statusLabel = statusLabel,
            gpsState = gpsState,
            lastSyncedAtMs = session?.lastSyncedAtMs ?: 0L
        )
    }

    private fun resolvePendingEvidenceState(
        db: StrictRecordsLocalDb,
        checkpoints: List<CollegeAttendanceCheckpoint>
    ): String {
        val latestNonOpen = checkpoints.lastOrNull { it.status != CP_OPEN }
        val openCp = checkpoints.lastOrNull { it.status == CP_OPEN }
        if (openCp != null && openCp.evidenceId.isNotBlank()) {
            return "DRAFT_SAVED"
        }
        val latest = latestNonOpen ?: return "NONE"
        return when (latest.status) {
            CP_APPROVED -> "APPROVED"
            CP_REJECTED -> "REJECTED"
            CP_MISSED_EXPIRED -> "MISSED_EXPIRED"
            CP_SUBMITTED -> {
                val hasPendingSync = runCatching {
                    db.readableDatabase.rawQuery(
                        "SELECT 1 FROM sync_events_queue WHERE event_type IN ('COLLEGE_ATTENDANCE_CLAIM_PENDING', 'COLLEGE_CHECKPOINT_COMPLETE_PENDING') AND sync_status != 'SYNCED' LIMIT 1",
                        null
                    ).use { it.moveToFirst() }
                }.getOrDefault(false)
                if (hasPendingSync) "UPLOAD_PENDING" else "AWAITING_REVIEW"
            }
            else -> "NONE"
        }
    }

    fun syncPendingSessionsAsync(context: Context) {
        val app = context.applicationContext
        val db = StrictRecordsLocalDb.getInstance(app)
        val session = db.getActiveCollegeAttendanceSession() ?: return
        val cps = db.getCollegeCheckpointsForSession(session.sessionId)
        val openCp = cps.lastOrNull { it.status == CP_OPEN }
        if (session.lastSyncedAtMs <= 0L && openCp != null) {
            CollegeAttendanceManager.startCollegeSessionRemote(app, session, openCp)
        }
        CollegeAttendanceManager.fetchCollegeSessionStatusRemote(app, session.attendanceDate) { _, _ -> }
    }

    fun consumePendingForegroundPromptIfAny(activity: Activity, nowMs: Long = System.currentTimeMillis()) {
        val app = activity.applicationContext
        val pendingCpId = prefs(app).getString(KEY_PENDING_FG_PROMPT_CP, "").orEmpty()
        if (pendingCpId.isBlank()) return
        val snapshot = getStatusSnapshot(app, nowMs = nowMs)
        if (!snapshot.hasActiveSession || snapshot.currentCheckpoint?.checkpointId != pendingCpId) {
            prefs(app).edit().remove(KEY_PENDING_FG_PROMPT_CP).apply()
            return
        }
        prefs(app).edit().remove(KEY_PENDING_FG_PROMPT_CP).apply()
        CollegeCheckpointPromptDialog.show(activity, snapshot)
    }

    internal fun resetForTesting(context: Context) {
        prefs(context.applicationContext).edit().clear().commit()
        CollegeCheckpointNotifier.cancelCheckpointNotification(context.applicationContext)
    }
}

/**
 * Standard background notification publisher for hourly college checkpoints.
 * Never invokes startActivity() from background, never calls setFullScreenIntent(),
 * and never triggers StrictBotReminderPopup overlays.
 */
object CollegeCheckpointNotifier {
    const val CHANNEL_ID = "strictrecords_college_checkpoints"
    const val ACTION_OPEN_COLLEGE_CHECKPOINT = "com.strictrecords.app.OPEN_COLLEGE_CHECKPOINT"
    const val NOTIFICATION_ID = 4201

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "College Attendance Checkpoints",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Hourly rolling college attendance checkpoint reminders"
                enableVibration(true)
                setShowBadge(true)
            }
            nm.createNotificationChannel(channel)
        }
    }

    fun buildOpenCheckpointPendingIntent(
        context: Context,
        session: CollegeAttendanceSession,
        checkpoint: CollegeAttendanceCheckpoint,
        requestCode: Int
    ): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            action = ACTION_OPEN_COLLEGE_CHECKPOINT
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra("OPEN_MODAL", "COLLEGE_CHECKPOINT")
            putExtra("SESSION_ID", session.sessionId)
            putExtra("CHECKPOINT_ID", checkpoint.checkpointId)
            putExtra("CHECKPOINT_INDEX", checkpoint.checkpointIndex)
            putExtra("PLACE_ID", session.placeId)
            putExtra("PLACE_NAME", session.placeName)
        }
        return PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    fun buildCheckpointNotification(
        context: Context,
        session: CollegeAttendanceSession,
        checkpoint: CollegeAttendanceCheckpoint,
        title: String,
        message: String
    ): Notification {
        ensureChannel(context)
        val openPi = buildOpenCheckpointPendingIntent(
            context = context,
            session = session,
            checkpoint = checkpoint,
            requestCode = (checkpoint.checkpointId.hashCode() and 0x7fffffff)
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(context, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(context)
        }
        builder
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(Notification.BigTextStyle().bigText(message))
            .setContentIntent(openPi)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            builder.setCategory(Notification.CATEGORY_REMINDER)
            builder.setPriority(Notification.PRIORITY_HIGH)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT_WATCH) {
            builder.addAction(
                Notification.Action.Builder(
                    android.R.drawable.ic_menu_edit,
                    "Open Checkpoint",
                    openPi
                ).build()
            )
        }
        return builder.build()
    }

    fun postCheckpointNotification(
        context: Context,
        session: CollegeAttendanceSession,
        checkpoint: CollegeAttendanceCheckpoint,
        title: String,
        message: String
    ) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val notif = buildCheckpointNotification(context, session, checkpoint, title, message)
        nm.notify(NOTIFICATION_ID, notif)
    }

    fun cancelCheckpointNotification(context: Context) {
        runCatching {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.cancel(NOTIFICATION_ID)
        }
    }
}

/**
 * Compact EverydayTropicalTheme in-app dialog shown ONLY when the app is in the foreground.
 */
object CollegeCheckpointPromptDialog {

    private var activeDialogRef: WeakReference<AlertDialog?> = WeakReference(null)

    fun show(
        activity: Activity,
        snapshot: CollegeCheckpointManager.CollegeSessionUiSnapshot,
        completedOrMissedSummary: String? = null,
        onSubmitProof: ((CollegeCheckpointManager.CollegeSessionUiSnapshot) -> Unit)? = null
    ) {
        if (activity.isFinishing || activity.isDestroyed) return
        runCatching { activeDialogRef.get()?.dismiss() }

        val p = EverydayTropicalTheme.palette(activity)
        val dp = { v: Float ->
            TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, activity.resources.displayMetrics).toInt()
        }

        val cp = snapshot.currentCheckpoint
        val cpIndex = cp?.checkpointIndex ?: 1
        val placeLabel = snapshot.placeName.ifBlank { "Registered College" }

        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18f), dp(16f), dp(18f), dp(16f))
            background = GradientDrawable().apply {
                cornerRadius = dp(18f).toFloat()
                setColor(Color.parseColor(p.surfaceSolid))
                setStroke(dp(1.2f), Color.parseColor(p.accentGold))
            }
        }

        val headerRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8f) }
        }
        headerRow.addView(TextView(activity).apply {
            text = "COLLEGE CHECKPOINT #$cpIndex"
            textSize = 11f
            typeface = EverydayTropicalTheme.sansBold(activity)
            setTextColor(Color.parseColor(p.green))
            letterSpacing = 0.08f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        headerRow.addView(
            TropicalDesignComponents.statusBadge(
                context = activity,
                label = if (snapshot.statusLabel == CollegeCheckpointManager.STATUS_PAUSED_GPS_SUSPENDED) "PAUSED" else "ACTIVE",
                tone = if (snapshot.statusLabel == CollegeCheckpointManager.STATUS_PAUSED_GPS_SUSPENDED) {
                    TropicalDesignComponents.BadgeTone.WARNING
                } else {
                    TropicalDesignComponents.BadgeTone.SUCCESS
                }
            )
        )
        container.addView(headerRow)

        container.addView(TextView(activity).apply {
            text = placeLabel
            textSize = 17f
            typeface = EverydayTropicalTheme.serifBold(activity)
            setTextColor(Color.parseColor(p.textPrimary))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(4f) }
        })

        if (!completedOrMissedSummary.isNullOrBlank()) {
            container.addView(TextView(activity).apply {
                text = completedOrMissedSummary
                textSize = 12f
                typeface = EverydayTropicalTheme.sansRegular(activity)
                setTextColor(Color.parseColor(p.amber))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(6f) }
            })
        }

        container.addView(TextView(activity).apply {
            text = "Next due in ${snapshot.formattedCountdown} · Completed today: ${snapshot.completedCount} · Evidence: ${snapshot.pendingEvidenceState}"
            textSize = 12.5f
            typeface = EverydayTropicalTheme.sansRegular(activity)
            setTextColor(Color.parseColor(p.textSecondary))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12f) }
        })

        val dialog = AlertDialog.Builder(activity)
            .setView(container)
            .setCancelable(true)
            .create()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        val btnRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        btnRow.addView(
            TropicalDesignComponents.secondaryButton(activity, "Dismiss") {
                dialog.dismiss()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    rightMargin = dp(8f)
                }
            }
        )
        btnRow.addView(
            TropicalDesignComponents.primaryButton(activity, "Submit Proof", useGold = true) {
                dialog.dismiss()
                if (onSubmitProof != null) {
                    onSubmitProof(snapshot)
                } else {
                    val intent = Intent(activity, LocationEvidenceCaptureActivity::class.java).apply {
                        putExtra(LocationEvidenceCaptureActivity.EXTRA_PLACE_ID, snapshot.placeId)
                        putExtra(LocationEvidenceCaptureActivity.EXTRA_ACTIVITY_TYPE, "COLLEGE_CHECKPOINT")
                        putExtra(LocationEvidenceCaptureActivity.EXTRA_ACTIVITY_ID, cp?.checkpointId.orEmpty())
                        putExtra(LocationEvidenceCaptureActivity.EXTRA_REQUIRED_PHOTOS, 2)
                        putExtra(LocationEvidenceCaptureActivity.EXTRA_EVIDENCE_CONTEXT, "COLLEGE_HOURLY_CHECKPOINT")
                    }
                    runCatching { activity.startActivity(intent) }
                }
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.3f)
            }
        )
        container.addView(btnRow)

        activeDialogRef = WeakReference(dialog)
        dialog.show()
    }

    internal fun isShowing(): Boolean = activeDialogRef.get()?.isShowing == true

    internal fun dismissForTesting() {
        runCatching { activeDialogRef.get()?.dismiss() }
        activeDialogRef = WeakReference(null)
    }
}
