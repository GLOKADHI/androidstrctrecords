@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Authoritative Positive-Only Points Policy:
 * - All new point events must satisfy `pointsDelta >= 0` (positive reward or 0-point neutral event).
 * - Legacy policy-generated penalty deductions are reversed once via idempotent positive
 *   adjustment transactions linked to the original transaction ID, while preserving the
 *   original historical record for audit.
 */
object PositivePointsLedgerPolicy {
    private const val PREFS_NAME = "positive_points_policy_v1"
    private const val KEY_REVERSED_IDS = "reversed_legacy_tx_ids"

    data class LegacyTransaction(
        val transactionId: String,
        val pointsDelta: Int,
        val category: String,
        val description: String,
        val isPolicyPenalty: Boolean
    )

    data class ReversalTransaction(
        val reversalId: String,
        val originalTransactionId: String,
        val pointsDelta: Int,
        val label: String
    )

    fun enforceNonNegativeDelta(requestedDelta: Int): Int = requestedDelta.coerceAtLeast(0)

    fun formatPositiveEventLabel(pointsDelta: Int, isPending: Boolean = false): String = when {
        isPending -> "Pending Review"
        pointsDelta > 0 -> "Reward Earned (+$pointsDelta pts)"
        else -> "Missed — No Points Awarded"
    }

    fun computeIdempotentReversals(
        context: Context,
        legacyTransactions: List<LegacyTransaction>
    ): List<ReversalTransaction> {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val alreadyReversed = prefs.getStringSet(KEY_REVERSED_IDS, emptySet())?.toMutableSet() ?: mutableSetOf()
        val reversals = mutableListOf<ReversalTransaction>()

        for (tx in legacyTransactions) {
            if (!tx.isPolicyPenalty || tx.pointsDelta >= 0) continue
            if (tx.transactionId in alreadyReversed) continue
            val restorePts = -tx.pointsDelta
            reversals.add(
                ReversalTransaction(
                    reversalId = "rev_${tx.transactionId}",
                    originalTransactionId = tx.transactionId,
                    pointsDelta = restorePts,
                    label = "Legacy Policy Penalty Reversal (+$restorePts pts)"
                )
            )
            alreadyReversed.add(tx.transactionId)
        }
        if (reversals.isNotEmpty()) {
            prefs.edit().putStringSet(KEY_REVERSED_IDS, alreadyReversed).apply()
        }
        return reversals
    }

    internal fun resetForTesting(context: Context) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
    }
}
