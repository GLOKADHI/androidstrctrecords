@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import org.json.JSONObject

/** Human-readable view only; never changes the event or the score ledger. */
object EventAuditPresentation {
    fun title(event: JSONObject): String =
        ScheduleTasksState.humanizeEventType(event.optString("event_type", "Score event"))

    fun details(event: JSONObject): String = buildString {
        val audit = event.optJSONObject("audit") ?: JSONObject()
        append(event.optString("description", title(event))).append("\n\n")
        event.optString("event_type").takeIf { it.isNotBlank() }?.let { append("Event type: $it\n") }
        event.optString("event_id", event.optString("id", audit.optString("event_id")))
            .takeIf { it.isNotBlank() }?.let { append("Record ID: $it\n") }
        event.optString("date").takeIf { it.isNotBlank() }?.let { append("Date: $it\n") }
        event.optString("timestamp").takeIf { it.isNotBlank() }?.let { append("Recorded: $it\n") }
        if (event.has("points")) {
            val points = event.optInt("points")
            append("Points change: ${if (points > 0) "+" else ""}$points\n")
        }
        if (audit.has("previous_balance")) append("Previous balance: ${audit.optInt("previous_balance")}\n")
        if (audit.has("new_balance")) append("New balance: ${audit.optInt("new_balance")}\n")
        audit.optString("timezone").takeIf { it.isNotBlank() }?.let { append("Time zone: $it\n") }
        event.optString("related_task_id").takeIf { it.isNotBlank() }?.let { append("Activity: $it\n") }
    }.trim()
}
