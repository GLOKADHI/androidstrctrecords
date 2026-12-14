@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import org.json.JSONObject

/** Provider names and attachment IDs are not separate reward entitlements. */
internal data class ProofAwardIdentity(
    val activityId: String = "",
    val submissionId: String = "",
    val evidenceId: String = "",
    val idempotencyKey: String = ""
) {
    fun matches(other: ProofAwardIdentity): Boolean =
        (activityId.isNotBlank() && activityId == other.activityId) ||
            (submissionId.isNotBlank() && submissionId == other.submissionId) ||
            (evidenceId.isNotBlank() && evidenceId == other.evidenceId) ||
            (idempotencyKey.isNotBlank() && idempotencyKey == other.idempotencyKey)

    companion object {
        fun from(audit: JSONObject): ProofAwardIdentity {
            fun value(key: String) = audit.optString(key).trim().takeUnless { it == "null" }.orEmpty()
            return ProofAwardIdentity(
                activityId = value("activity_id").ifBlank { value("related_task_id") },
                submissionId = value("submission_id"),
                evidenceId = value("evidence_id"),
                idempotencyKey = value("idempotency_key").ifBlank { value("wakeup_idempotency_key") }
            )
        }
    }
}
