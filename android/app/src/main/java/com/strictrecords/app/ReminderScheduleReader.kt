@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context

/** Reads persisted reminder metadata only; never generates/reconciles a schedule. */
internal object ReminderScheduleReader {
    fun read(context: Context, activityId: String, mode: String): ReminderSchedule? = runCatching {
        val db = StrictRecordsLocalDb.getInstance(context)
        val where: String
        val args: Array<String>
        when {
            activityId.isNotBlank() -> {
                where = "date = ? AND (activity_id = ? OR (? = 'ACT-WAKEUP' AND type = 'WAKE_UP'))"
                args = arrayOf(db.nowDate(), activityId, activityId)
            }
            mode == "GYM_TIME" -> { where = "date = ? AND type = 'GYM'"; args = arrayOf(db.nowDate()) }
            mode.startsWith("WAKEUP") -> { where = "date = ? AND type = 'WAKE_UP'"; args = arrayOf(db.nowDate()) }
            else -> return@runCatching null
        }
        db.readableDatabase.query("scheduled_activities", arrayOf("title", "window_start", "window_end"),
            where, args, null, null, "window_start ASC", "1").use { cursor ->
            if (!cursor.moveToFirst()) return@runCatching null
            val start = db.parseIsoToMs(cursor.getString(1).orEmpty())
            val end = db.parseIsoToMs(cursor.getString(2).orEmpty())
            if (start <= 0L || end <= start) null
            else ReminderSchedule(cursor.getString(0).orEmpty(), start, end, timeZoneId = db.scheduleTimezone())
        }
    }.getOrNull()
}
