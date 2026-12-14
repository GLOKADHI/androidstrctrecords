@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import org.json.JSONObject

/** Uses the backend's confirmed interval boundaries; never a reporting/prebook timestamp. */
internal object ExamProtectionRules {
    data class Window(val startMs: Long, val resumeMs: Long, val examIds: List<String>)
    fun windows(snapshot: JSONObject): List<Window> {
        if(snapshot.optString("authority")!="BACKEND")return emptyList()
        val records=snapshot.optJSONArray("records") ?: return emptyList()
        val confirmed=mutableMapOf<String,Int>()
        for(i in 0 until records.length()) {
            val r=records.optJSONObject(i) ?: continue
            if(r.optString("kind")=="EXAM" && r.optString("status") in setOf("CONFIRMED","SCHEDULED"))
                confirmed[r.optString("booking_id")]=r.optInt("version")
        }
        val raw=snapshot.optJSONArray("protection_windows") ?: return emptyList()
        return (0 until raw.length()).mapNotNull {i->
            val w=raw.optJSONObject(i) ?: return@mapNotNull null
            val start=w.optLong("start_ms");val end=w.optLong("resume_ms")
            val ids=w.optJSONArray("exam_ids") ?: return@mapNotNull null
            val versions=w.optJSONObject("versions") ?: return@mapNotNull null
            val names=(0 until ids.length()).map {ids.optString(it)}
            if(start<=0 || end<=start || end-start>7*86400_000L || names.isEmpty() ||
                names.any {it.isBlank() || confirmed[it]!=versions.optInt(it,-1)}) null
            else Window(start,end,names)
        }.sortedBy {it.startMs}
    }
    fun active(snapshot: JSONObject,now: Long)=windows(snapshot).firstOrNull {now>=it.startMs && now<it.resumeMs}
    fun overlaps(snapshot: JSONObject,start: Long,end: Long)=windows(snapshot).any {start<it.resumeMs && end>it.startMs}
    fun nextBoundary(snapshot: JSONObject,now: Long)=windows(snapshot).flatMap {listOf(it.startMs,it.resumeMs)}.filter {it>now}.minOrNull()
}
