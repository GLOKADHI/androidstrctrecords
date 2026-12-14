@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.os.Build
import androidx.core.app.NotificationCompat

/**
 * Authoritative, deduplicated notifications for background proof upload,
 * AI validation, manual review, rejection, and retryable failures.
 * Never reports points credited without confirming the authoritative points ledger.
 */
object ProofNotificationHelper {

    const val RESULT_CHANNEL_ID = "strictrecords_proof_results"
    private const val PROGRESS_CHANNEL_ID = PersistentUploadQueueManager.CHANNEL_ID
    private const val NOTIF_ID_BASE = 96400
    private const val DEDUP_TABLE = "proof_notification_dedup"

    interface Poster {
        fun post(context: Context, notifId: Int, channelId: String, title: String, body: String, highPriority: Boolean)
    }

    private object AndroidPoster : Poster {
        override fun post(context: Context, notifId: Int, channelId: String, title: String, body: String, highPriority: Boolean) {
            runCatching {
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    val importance = if (highPriority) NotificationManager.IMPORTANCE_HIGH else NotificationManager.IMPORTANCE_LOW
                    if (nm.getNotificationChannel(channelId) == null) {
                        val name = if (highPriority) "StrictRecords Proof Results" else "StrictRecords Proof Uploads"
                        nm.createNotificationChannel(
                            NotificationChannel(channelId, name, importance).apply {
                                description = if (highPriority) "Final AI validation and points credit notifications" else "Background proof upload progress"
                                setShowBadge(highPriority)
                            }
                        )
                    }
                }
                val intent = Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                }
                val pi = PendingIntent.getActivity(
                    context,
                    notifId,
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                val notif = NotificationCompat.Builder(context, channelId)
                    .setSmallIcon(R.drawable.ic_launcher)
                    .setContentTitle(title)
                    .setContentText(body)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                    .setPriority(if (highPriority) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_LOW)
                    .setContentIntent(pi)
                    .setOnlyAlertOnce(true)
                    .setAutoCancel(true)
                    .build()
                nm.notify(notifId, notif)
            }
        }
    }

    @Volatile
    private var testPoster: Poster? = null

    @Volatile
    private var inMemoryTestDedup: MutableSet<String>? = null

    internal fun setTestingHooks(poster: Poster?, useMemoryDedup: Boolean = poster != null) {
        testPoster = poster
        inMemoryTestDedup = if (useMemoryDedup) mutableSetOf() else null
    }

    @Synchronized
    private fun claimOnce(context: Context, dedupKey: String): Boolean {
        val mem = inMemoryTestDedup
        if (mem != null) {
            return mem.add(dedupKey)
        }
        return runCatching {
            val db = StrictRecordsLocalDb.getInstance(context.applicationContext)
            db.writableDatabase.execSQL(
                "CREATE TABLE IF NOT EXISTS $DEDUP_TABLE (dedup_key TEXT PRIMARY KEY, sent_at TEXT NOT NULL)"
            )
            val rowId = db.writableDatabase.insertWithOnConflict(
                DEDUP_TABLE,
                null,
                ContentValues().apply {
                    put("dedup_key", dedupKey)
                    put("sent_at", db.nowIso())
                },
                SQLiteDatabase.CONFLICT_IGNORE
            )
            rowId != -1L
        }.getOrDefault(false)
    }

    @Synchronized
    private fun alreadySent(context: Context, dedupKey: String): Boolean {
        val mem = inMemoryTestDedup
        if (mem != null) return dedupKey in mem
        return runCatching {
            val db = StrictRecordsLocalDb.getInstance(context.applicationContext)
            db.writableDatabase.execSQL(
                "CREATE TABLE IF NOT EXISTS $DEDUP_TABLE (dedup_key TEXT PRIMARY KEY, sent_at TEXT NOT NULL)"
            )
            db.readableDatabase.rawQuery(
                "SELECT 1 FROM $DEDUP_TABLE WHERE dedup_key = ? LIMIT 1",
                arrayOf(dedupKey)
            ).use { it.moveToFirst() }
        }.getOrDefault(false)
    }

    private fun notifIdFor(submissionId: String): Int =
        NOTIF_ID_BASE + (submissionId.hashCode() and 0x0FFF)

    fun notifyUploaded(context: Context, submissionId: String, providerLabel: String = "Gemini"): Boolean {
        if (!claimOnce(context, "UPLOADED:$submissionId")) return false
        val body = "StrictRecords: Evidence uploaded successfully. $providerLabel analysis is in progress."
        (testPoster ?: AndroidPoster).post(
            context = context,
            notifId = notifIdFor(submissionId),
            channelId = PROGRESS_CHANNEL_ID,
            title = "Evidence Uploaded · Analysing",
            body = body,
            highPriority = false
        )
        return true
    }

    fun notifyApproved(
        context: Context,
        db: StrictRecordsLocalDb,
        submissionId: String,
        date: String,
        activityId: String,
        evidenceId: String,
        candidatePoints: Int
    ): Boolean {
        if (!claimOnce(context, "FINAL:$submissionId:APPROVED")) return false
        val verifiedPoints = if (candidatePoints > 0) {
            val ledger = runCatching {
                ProofAwardLedger.existing(
                    db.writableDatabase,
                    date,
                    false,
                    org.json.JSONObject()
                        .put("activity_id", activityId)
                        .put("submission_id", submissionId)
                        .put("evidence_id", evidenceId)
                )
            }.getOrNull()
            if (ledger != null && ledger.points > 0) {
                ledger.points
            } else {
                val lookupKey = evidenceId.ifBlank { submissionId }
                if (lookupKey.isNotBlank()) {
                    runCatching {
                        db.readableDatabase.rawQuery(
                            "SELECT points FROM score_events WHERE date = ? AND event_type IN ('PROOF_APPROVED', 'TASK_VERIFIED', 'HOURLY_WATER_INTAKE') AND points > 0 AND audit_json LIKE ? ORDER BY rowid DESC LIMIT 1",
                            arrayOf(date, "%$lookupKey%")
                        ).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
                    }.getOrDefault(0)
                } else 0
            }
        } else 0

        val body = if (verifiedPoints > 0) {
            "StrictRecords: Your proof has been approved. Points credited: +$verifiedPoints."
        } else {
            "StrictRecords: Your proof has been approved."
        }
        (testPoster ?: AndroidPoster).post(
            context = context,
            notifId = notifIdFor(submissionId),
            channelId = RESULT_CHANNEL_ID,
            title = if (verifiedPoints > 0) "Proof Approved (+$verifiedPoints pts)" else "Proof Approved",
            body = body,
            highPriority = true
        )
        return true
    }

    fun notifyRejected(context: Context, submissionId: String, reason: String): Boolean {
        if (!claimOnce(context, "FINAL:$submissionId:REJECTED")) return false
        val clean = reason.trim().ifBlank { "Evidence did not meet validation criteria." }.take(140)
        val body = "StrictRecords: Your proof was rejected. $clean"
        (testPoster ?: AndroidPoster).post(
            context = context,
            notifId = notifIdFor(submissionId),
            channelId = RESULT_CHANNEL_ID,
            title = "Proof Rejected (0 pts)",
            body = body,
            highPriority = true
        )
        return true
    }

    fun notifyManualReview(context: Context, submissionId: String, reason: String): Boolean {
        if (!claimOnce(context, "FINAL:$submissionId:MANUAL_REVIEW")) return false
        val clean = reason.trim().ifBlank { "Queued for manual review." }.take(140)
        val body = "StrictRecords: Manual review is required. $clean"
        (testPoster ?: AndroidPoster).post(
            context = context,
            notifId = notifIdFor(submissionId),
            channelId = RESULT_CHANNEL_ID,
            title = "Manual Review Required",
            body = body,
            highPriority = true
        )
        return true
    }

    fun notifyRetryableFailure(context: Context, submissionId: String): Boolean {
        if (alreadySent(context, "FINAL:$submissionId:APPROVED") ||
            alreadySent(context, "FINAL:$submissionId:REJECTED") ||
            alreadySent(context, "FINAL:$submissionId:MANUAL_REVIEW")
        ) {
            return false
        }
        if (!claimOnce(context, "RETRY_FAIL:$submissionId")) return false
        val body = "StrictRecords: Analysis could not finish. Your evidence is saved and will retry."
        (testPoster ?: AndroidPoster).post(
            context = context,
            notifId = notifIdFor(submissionId),
            channelId = PROGRESS_CHANNEL_ID,
            title = "Saved Locally · Will Retry",
            body = body,
            highPriority = false
        )
        return true
    }

    /**
     * Dispatches a single deduplicated completion notification once AI analysis and
     * points ledger processing finish (never claiming points credited while still pending ledger commit).
     */
    fun notifyAnalysisAndPointsComplete(
        context: Context,
        db: StrictRecordsLocalDb,
        submissionId: String,
        finalState: String,
        date: String,
        activityId: String,
        evidenceId: String,
        candidatePoints: Int,
        pointsTransactionStatus: String,
        reason: String = ""
    ): Boolean {
        val normState = finalState.trim().uppercase()
        val normTx = pointsTransactionStatus.trim().uppercase()
        return when (normState) {
            PersistentUploadQueueManager.States.APPROVED,
            PersistentUploadQueueManager.States.COMPLETED,
            EvidenceProcessingManager.States.POINTS_CREDITED -> {
                if (normTx == "PENDING_LEDGER_COMMIT") {
                    false
                } else {
                    notifyApproved(
                        context = context,
                        db = db,
                        submissionId = submissionId,
                        date = date,
                        activityId = activityId,
                        evidenceId = evidenceId,
                        candidatePoints = candidatePoints
                    )
                }
            }
            PersistentUploadQueueManager.States.REJECTED -> notifyRejected(context, submissionId, reason)
            PersistentUploadQueueManager.States.MANUAL_REVIEW -> notifyManualReview(context, submissionId, reason)
            else -> false
        }
    }
}
