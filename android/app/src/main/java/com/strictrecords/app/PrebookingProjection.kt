@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject

/** Authoritative schedule projection only. No points ledger, history or proof approval writes. */
internal object PrebookingProjection {
    private val terminal=setOf("VERIFIED","COMPLETED","SUBMITTED","VALIDATING","AI_PROVISIONAL","REJECTED","MISSED","CLOSED","REJECTED_LATE")
    @Synchronized fun apply(context: Context,state: JSONObject) {
        val engine=StrictRecordsLocalDb.getInstance(context)
        val db=engine.writableDatabase
        val records=state.optJSONArray("records") ?: JSONArray()
        db.beginTransaction()
        try {
            for(i in 0 until records.length())project(engine,db,records.getJSONObject(i))
            reconcile(context,state,db)
            db.setTransactionSuccessful()
        } finally {db.endTransaction()}
    }
    private fun project(engine: StrictRecordsLocalDb,db: SQLiteDatabase,r: JSONObject) {
        val start=engine.parseIsoToMs(r.getString("start"));val end=engine.parseIsoToMs(r.getString("end"))
        require(start>0 && end>start) {"Invalid confirmed schedule times"}
        val id=r.getString("booking_id");val key="ACT-$id";val kind=r.getString("kind")
        val applied=db.rawQuery("SELECT details_json FROM scheduled_activities WHERE activity_id=?",arrayOf(key)).use {
            if(it.moveToFirst())runCatching {JSONObject(it.getString(0)).optInt("backend_prebooking_version")}.getOrDefault(0) else 0
        }
        if(applied>=r.getInt("version"))return
        val fields=r.getJSONObject("fields")
        fun value(k: String)=fields.optJSONObject(k)?.optString("normalized")?.takeUnless {it=="null"}.orEmpty()
        val title=value("exam_name").ifBlank {value("movie_title")}.ifBlank {"${value("origin")} → ${value("destination")}"}
        val details=JSONObject().put("prebooking_id",id).put("booking_id",id).put("is_prebooked",true)
            .put("backend_prebooking_version",r.getInt("version")).put("original_fields",fields)
            .put("booking_status",r.getString("status")).put("source_import_id",r.getString("source_import_id"))
        var ws=start;var we=end;var configured=0
        var status=if(kind=="EXAM")"EXCUSED" else if(kind=="MOVIE")"CONFIRMED" else "SCHEDULED"
        if(kind=="MOVIE") {
            ws=start-90*60_000L;we=end+90*60_000L
            details.put("movie_booking_id",id).put("movie_title",value("movie_title")).put("cinema_name",value("cinema_name"))
                .put("lock_start_ms",ws).put("lock_end_ms",we).put("reservation_start_ms",ws).put("reservation_end_ms",we)
                .put("proof_window_open_ms",end-5*60_000L).put("proof_deadline_ms",end+60*60_000L)
        } else if(kind=="TRAVEL") {
            ws=end;we=end+2*3600_000L;configured=10
            details.put("departure_ms",start).put("travel_end_ms",end).put("duration_hours",(end-start)/3600_000.0)
                .put("proof_window_start_ms",ws).put("proof_window_end_ms",we).put("description",title)
        }
        if(r.optString("status")=="CANCELLED")status="CANCELLED"
        fun putActivity(activityId: String,type: String,from: Long,to: Long,target: Long,initialStatus: String) {
            val old=db.rawQuery("SELECT status,details_json FROM scheduled_activities WHERE activity_id=?",arrayOf(activityId)).use {
                if(it.moveToFirst())it.getString(0) to JSONObject(it.getString(1)) else null
            }
            if(old?.first in terminal)return // A revised timetable cannot rewrite a finalized activity.
            val merged=old?.second ?: JSONObject();details.keys().forEach {merged.put(it,details.get(it))}
            val row=ContentValues().apply {
                put("activity_id",activityId);put("account_id",r.optString("account_id","user_lok"));put("type",type)
                put("title",title);put("date",engine.formatMsToIso(start).take(10));put("scheduled_time",engine.formatMsToIso(target))
                put("window_start",engine.formatMsToIso(from));put("window_end",engine.formatMsToIso(to))
                put("notification_time",engine.formatMsToIso(if(type=="TRAVEL")from-60_000L else from))
                put("status",initialStatus);put("points",0);put("configured_points",configured)
                put("schedule_id",id);put("schedule_version",r.getInt("version"))
                put("validation_rule",if(type=="TRAVEL")"ACTIVITY_PHOTO_PROOF" else "DOCUMENT_GEMMA_CONFIRMED")
                put("details_json",merged.toString())
            }
            if(old==null)db.insertOrThrow("scheduled_activities",null,row)
            else {row.remove("activity_id");db.update("scheduled_activities",row,"activity_id=?",arrayOf(activityId))}
        }
        putActivity(key,kind,ws,we,start,status)
        if(kind=="MOVIE") {
            putActivity("$key-PROOF","MOVIE_PROOF",end-5*60_000L,end+60*60_000L,end-5*60_000L,if(status=="CANCELLED")status else "SCHEDULED")
            val row=ContentValues().apply {
                put("movie_booking_id",id);put("account_id",r.optString("account_id","user_lok"));put("date",engine.formatMsToIso(start).take(10))
                put("show_date",engine.formatMsToIso(start).take(10));put("movie_title",value("movie_title"));put("cinema_name",value("cinema_name"))
                put("start_time",engine.formatMsToIso(start).substring(11,16));put("end_time",engine.formatMsToIso(end).substring(11,16))
                put("duration_minutes",(end-start)/60_000L);put("lock_start_ms",ws);put("lock_end_ms",we)
                put("lock_start_time",engine.formatMsToIso(ws));put("lock_end_time",engine.formatMsToIso(we))
                put("status",if(status=="CANCELLED")"CANCELLED" else MovieBookingRules.STATE_MOVIE_BOOKING_CONFIRMED)
                put("validation_status","VERIFIED");put("ticket_evidence_id","doc-$id");put("details_json",details.toString())
                put("created_at",r.getString("submitted_at"));put("updated_at",engine.nowIso())
            }
            val exists=db.rawQuery("SELECT 1 FROM movie_bookings WHERE movie_booking_id=?",arrayOf(id)).use {it.moveToFirst()}
            if(exists)db.update("movie_bookings",row,"movie_booking_id=?",arrayOf(id)) else db.insertOrThrow("movie_bookings",null,row)
        }
    }
    fun reconcile(context: Context,state: JSONObject=ExamProtectionManager.snapshot(context),store: SQLiteDatabase?=null) {
        val engine=StrictRecordsLocalDb.getInstance(context);val db=store ?: engine.writableDatabase
        val windows=ExamProtectionRules.windows(state)
        val records=state.optJSONArray("records") ?: JSONArray()
        val holds=(0 until records.length()).map {records.getJSONObject(it)}.filter {it.optString("status")=="CONFIRMED" && it.optString("kind") in setOf("MOVIE","TRAVEL")}
        db.rawQuery("SELECT activity_id,type,scheduled_time,status,points,details_json FROM scheduled_activities WHERE type IN ('HOURLY','BATH','GYM')",null).use {cursor->
            while(cursor.moveToNext()) {
                val id=cursor.getString(0);val type=cursor.getString(1);val status=cursor.getString(3)
                if(status in terminal)continue
                val details=runCatching {JSONObject(cursor.getString(5))}.getOrDefault(JSONObject())
                val end=if(type=="HOURLY")engine.parseIsoToMs(cursor.getString(2)) else details.optLong("activity_end_ms",details.optLong(if(type=="BATH")"bath_end_ms" else "gym_end_ms"))
                val start=if(type=="HOURLY")end-3600_000L else details.optLong("activity_start_ms",details.optLong(if(type=="BATH")"bath_start_ms" else "gym_start_ms"))
                if(start<=0 || end<=start)continue
                val exam=windows.firstOrNull {it.startMs<=start && end<=it.resumeMs}
                val hold=if(type=="HOURLY")holds.firstOrNull {r->
                    val from=engine.parseIsoToMs(r.getString("start"))-(if(r.optString("kind")=="MOVIE")90*60_000L else 0L)
                    val to=engine.parseIsoToMs(r.getString("end"))+(if(r.optString("kind")=="MOVIE")90*60_000L else 0L)
                    start<to && end>from
                } else null
                val prior=details.optBoolean("suppressed_by_confirmed_prebooking")
                val row=ContentValues()
                if(exam!=null || hold!=null) {
                    if(prior && status=="EXCUSED")continue
                    if(!prior)details.put("prebooking_previous_status",status).put("prebooking_previous_points",cursor.getInt(4))
                    details.put("suppressed_by_confirmed_prebooking",true).put("suppression_reason",if(exam!=null)"Excused — confirmed examination protection" else "Excused — confirmed ticket booking")
                    row.put("status","EXCUSED");row.put("points",0)
                } else if(prior) {
                    // No retroactive penalty when a previously protected interval is cancelled after it passed.
                    if(end<=engine.authoritativeNowMs())continue
                    row.put("status",details.optString("prebooking_previous_status","SCHEDULED"));row.put("points",details.optInt("prebooking_previous_points"))
                    listOf("suppressed_by_confirmed_prebooking","prebooking_previous_status","prebooking_previous_points","suppression_reason").forEach {details.remove(it)}
                } else continue
                row.put("details_json",details.toString());db.update("scheduled_activities",row,"activity_id=?",arrayOf(id))
            }
        }
    }
}
