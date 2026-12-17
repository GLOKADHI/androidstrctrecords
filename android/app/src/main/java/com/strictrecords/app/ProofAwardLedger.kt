@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject

/** One serialized commit gate shared by local evaluation, review and PC synchronization. */
internal object ProofAwardLedger {
    data class Credit(
        val eventId: String,
        val points: Int,
        val identity: ProofAwardIdentity,
        val audit: JSONObject,
        val eventType: String
    )

    data class WakeUpCreditReconciliationResult(
        val success: Boolean,
        val status: String,
        val transactionVerified: Boolean,
        val transactionId: String? = null,
        val idempotencyKey: String = "",
        val pointsAwarded: Int = 0,
        val deduplicated: Boolean = false,
        val recoverable: Boolean = false,
        val recoveryAction: String = "",
        val errorMessage: String = ""
    )

    fun wakeUpIdempotencyKey(accountId: String, date: String): String {
        val cleanAcc = accountId.trim().ifBlank { "user_lok" }
        val cleanDate = date.trim()
        return "wakeup_award_${cleanAcc}_$cleanDate"
    }

    fun wakeUpTransactionId(accountId: String, date: String, dev: Boolean = false): String {
        val key = wakeUpIdempotencyKey(accountId, date)
        return if (dev) "pts_${key}_dev" else "pts_$key"
    }

    fun identity(store: SQLiteDatabase, audit: JSONObject): ProofAwardIdentity {
        val value = ProofAwardIdentity.from(audit)
        if (value.activityId.isNotBlank() && value.idempotencyKey.isNotBlank()) return value
        if (value.evidenceId.isBlank() && value.submissionId.isBlank()) return value
        return store.rawQuery(
            "SELECT activity_id, submission_id FROM proof_reviews WHERE " +
                "(evidence_id = ? AND ? != '') OR (submission_id = ? AND ? != '') ORDER BY submitted_at LIMIT 1",
            arrayOf(value.evidenceId, value.evidenceId, value.submissionId, value.submissionId)
        ).use { c ->
            if (c.moveToFirst()) {
                value.copy(
                    activityId = value.activityId.ifBlank { c.getString(0).orEmpty() },
                    submissionId = value.submissionId.ifBlank { c.getString(1).orEmpty() }
                )
            } else value
        }
    }

    fun credits(store: SQLiteDatabase, date: String, dev: Boolean): List<Credit> =
        store.rawQuery(
            "SELECT event_id, points, audit_json, event_type FROM score_events WHERE date = ? AND is_dev_mode = ? " +
                "AND event_type IN ('PROOF_APPROVED', 'TASK_VERIFIED', 'WAKEUP_COMPLETED') AND points > 0 ORDER BY timestamp, rowid",
            arrayOf(date, if (dev) "1" else "0")
        ).use { c ->
            buildList {
                while (c.moveToNext()) {
                    val audit = runCatching { JSONObject(c.getString(2)) }.getOrDefault(JSONObject())
                    add(Credit(c.getString(0), c.getInt(1), identity(store, audit), audit, c.getString(3)))
                }
            }
        }

    fun existing(store: SQLiteDatabase, date: String, dev: Boolean, audit: JSONObject): Credit? {
        val candidate = identity(store, audit)
        return credits(store, date, dev).firstOrNull { credit ->
            credit.identity.matches(candidate) ||
                (candidate.idempotencyKey.isNotBlank() && credit.eventId == "pts_${candidate.idempotencyKey}${if (dev) "_dev" else ""}")
        }
    }

    fun verifyTransactionExists(
        store: SQLiteDatabase,
        transactionId: String,
        date: String,
        dev: Boolean = false
    ): Credit? {
        if (transactionId.isBlank()) return null
        return store.rawQuery(
            "SELECT event_id, points, audit_json, event_type FROM score_events WHERE event_id = ? AND date = ? AND is_dev_mode = ? AND points >= 0 LIMIT 1",
            arrayOf(transactionId, date, if (dev) "1" else "0")
        ).use { c ->
            if (c.moveToFirst()) {
                val audit = runCatching { JSONObject(c.getString(2)) }.getOrDefault(JSONObject())
                Credit(c.getString(0), c.getInt(1), identity(store, audit), audit, c.getString(3))
            } else null
        }
    }

    fun insertOnce(store: SQLiteDatabase, values: ContentValues): Long {
        store.beginTransaction()
        try {
            val eventType = values.getAsString("event_type").orEmpty()
            val pts = values.getAsInteger("points") ?: 0
            if (eventType in listOf("PROOF_APPROVED", "TASK_VERIFIED", "WAKEUP_COMPLETED") && pts > 0) {
                val audit = runCatching { JSONObject(values.getAsString("audit_json").orEmpty()) }.getOrDefault(JSONObject())
                val date = values.getAsString("date").orEmpty()
                val dev = (values.getAsInteger("is_dev_mode") ?: 0) != 0
                if (existing(store, date, dev, audit) != null) {
                    store.setTransactionSuccessful()
                    return -1L
                }
            }
            val inserted = store.insertWithOnConflict("score_events", null, values, SQLiteDatabase.CONFLICT_IGNORE)
            store.setTransactionSuccessful()
            return inserted
        } finally {
            store.endTransaction()
        }
    }

    /**
     * Atomically credits wake-up points under idempotency key `wakeup_award_<account_id>_<date>`
     * and verifies the transaction row exists in `score_events`.
     * Returns POINTS_CREDIT_RECONCILIATION_ERROR if approved but ledger write/verification fails.
     */
    fun reconcileAndCreditWakeUp(
        store: SQLiteDatabase,
        accountId: String,
        date: String,
        evidenceId: String,
        submissionId: String,
        points: Int,
        validationStatus: String,
        dev: Boolean = false,
        timestamp: String = "",
        ledgerState: String = "CONFIRMED",
        writerOverride: ((ContentValues) -> Long)? = null
    ): WakeUpCreditReconciliationResult {
        val cleanAccount = accountId.trim().ifBlank { "user_lok" }
        val idemKey = wakeUpIdempotencyKey(cleanAccount, date)
        val txId = wakeUpTransactionId(cleanAccount, date, dev)
        if (dev) {
            return WakeUpCreditReconciliationResult(
                success = true,
                status = "DEMO_NO_CREDIT",
                transactionVerified = false,
                transactionId = null,
                idempotencyKey = idemKey,
                pointsAwarded = 0
            )
        }
        val normStatus = validationStatus.trim().uppercase()
        if (normStatus != "APPROVED") {
            return WakeUpCreditReconciliationResult(
                success = false,
                status = if (normStatus == "REJECTED") "REJECTED" else normStatus.ifBlank { "NOT_APPROVED" },
                transactionVerified = false,
                transactionId = null,
                idempotencyKey = idemKey,
                pointsAwarded = 0,
                errorMessage = "Points cannot be credited unless validation status is APPROVED."
            )
        }

        val auditProbe = JSONObject().apply {
            put("idempotency_key", idemKey)
            put("account_id", cleanAccount)
            put("evidence_id", evidenceId)
            put("submission_id", submissionId)
            put("activity_id", idemKey)
        }

        val existingWakeUpTx = verifyTransactionExists(store, txId, date, dev)
        if (existingWakeUpTx != null) {
            return WakeUpCreditReconciliationResult(
                success = true,
                status = "APPROVED_POINTS_CREDITED",
                transactionVerified = true,
                transactionId = existingWakeUpTx.eventId,
                idempotencyKey = idemKey,
                pointsAwarded = existingWakeUpTx.points,
                deduplicated = true
            )
        }

        val existingCredit = existing(store, date, dev, auditProbe)
        if (existingCredit != null) {
            val verifiedExisting = verifyTransactionExists(store, existingCredit.eventId, date, dev)
            if (verifiedExisting != null) {
                return WakeUpCreditReconciliationResult(
                    success = true,
                    status = "APPROVED_POINTS_CREDITED",
                    transactionVerified = true,
                    transactionId = verifiedExisting.eventId,
                    idempotencyKey = idemKey,
                    pointsAwarded = verifiedExisting.points,
                    deduplicated = true
                )
            }
        }

        val resolvedLedgerState = ledgerState.trim().uppercase().ifBlank { "CONFIRMED" }
        val safePoints = points.coerceAtLeast(0)
        val auditJson = JSONObject().apply {
            put("idempotency_key", idemKey)
            put("transaction_id", txId)
            put("account_id", cleanAccount)
            put("evidence_id", evidenceId)
            put("submission_id", submissionId)
            put("activity_id", idemKey)
            put("related_task_id", idemKey)
            put("validation_status", "APPROVED")
            put("ledger_state", resolvedLedgerState)
            put("Therefore", if (safePoints > 0) "+$safePoints points" else "0 points (Wake-Up Reward Window Closed)")
        }
        val desc = if (safePoints > 0) {
            "Wake-up verification approved (+$safePoints pts)"
        } else {
            "Wake-up verification approved (0 pts · ${WakeUpRewardPolicy.WINDOW_CLOSED_LABEL})"
        }
        val cv = ContentValues().apply {
            put("event_id", txId)
            put("date", date)
            put("is_dev_mode", if (dev) 1 else 0)
            put("timestamp", timestamp.ifBlank { "${date}T07:30:00" })
            put("event_type", "PROOF_APPROVED")
            put("description", desc)
            put("points", safePoints)
            put("ledger_state", resolvedLedgerState)
            put("audit_json", auditJson.toString())
        }

        val writeErr = runCatching {
            val rowId = writerOverride?.invoke(cv) ?: insertOnce(store, cv)
            if (rowId == -1L && existing(store, date, dev, auditProbe) == null && verifyTransactionExists(store, txId, date, dev) == null) {
                throw IllegalStateException("Ledger insert returned -1 without an existing credit row")
            }
        }.exceptionOrNull()

        val verified = if (writeErr == null) verifyTransactionExists(store, txId, date, dev) else null
        if (writeErr != null || verified == null) {
            val msg = writeErr?.message ?: "Points transaction $txId not found in score_events ledger"
            return WakeUpCreditReconciliationResult(
                success = false,
                status = "POINTS_CREDIT_RECONCILIATION_ERROR",
                transactionVerified = false,
                transactionId = null,
                idempotencyKey = idemKey,
                pointsAwarded = 0,
                recoverable = true,
                recoveryAction = "Retry Points Credit",
                errorMessage = msg
            )
        }

        return WakeUpCreditReconciliationResult(
            success = true,
            status = "APPROVED_POINTS_CREDITED",
            transactionVerified = true,
            transactionId = verified.eventId,
            idempotencyKey = idemKey,
            pointsAwarded = verified.points,
            deduplicated = false
        )
    }

    fun reversalId(eventId: String) = "se_duplicate_reversal_" + LedgerSyncRules.sha256(eventId).take(24)

    fun isReversed(store: SQLiteDatabase, eventId: String): Boolean = store.rawQuery(
        "SELECT 1 FROM score_events WHERE event_id = ? AND event_type = 'REVERSAL' AND points < 0",
        arrayOf(reversalId(eventId))
    ).use { it.moveToFirst() }

    /** Restore projections to the committed amount; delayed PROCESSING/review messages cannot downgrade it. */
    fun restoreActivity(store: SQLiteDatabase, credit: Credit) {
        val id = credit.identity.activityId
        if (id.isBlank()) return
        val details = store.rawQuery("SELECT details_json FROM scheduled_activities WHERE activity_id = ?", arrayOf(id))
            .use { c -> if (c.moveToFirst()) runCatching { JSONObject(c.getString(0)) }.getOrDefault(JSONObject()) else JSONObject() }
        details.put("ai_validation_state", "APPROVED").put("ai_score", credit.points)
            .put("server_validation_status", "VERIFIED")
        if (credit.identity.evidenceId.isNotBlank()) details.put("evidence_id", credit.identity.evidenceId)
        if (credit.identity.submissionId.isNotBlank()) details.put("submission_id", credit.identity.submissionId)
        store.execSQL(
            "UPDATE scheduled_activities SET status='VERIFIED', attendance_status='PRESENT', " +
                "validation_status='VERIFIED', points=?, details_json=? WHERE activity_id=?",
            arrayOf<Any>(credit.points, details.toString(), id)
        )
        store.execSQL(
            "UPDATE proof_reviews SET points_awarded=? WHERE evidence_id=?",
            arrayOf<Any>(credit.points, credit.identity.evidenceId)
        )
    }
}
