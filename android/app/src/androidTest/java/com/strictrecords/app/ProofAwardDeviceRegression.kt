package com.strictrecords.app

import android.app.Activity
import android.app.Instrumentation
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.os.Bundle
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Real SQLite race/replay checks, isolated from the user's ledger and preferences. */
object ProofAwardDeviceRegression {
    fun run(i: Instrumentation) {
        val target = i.targetContext
        val production = StrictRecordsLocalDb.getInstance(target)
        fun liveLedger() = production.readableDatabase.rawQuery(
            "SELECT event_id, points, audit_json FROM score_events ORDER BY event_id", null
        ).use { c -> buildString { while (c.moveToNext()) append(c.getString(0)).append(c.getInt(1)).append(c.getString(2)) } }
        val before = LedgerSyncRules.sha256(liveLedger())
        val root = File(target.cacheDir, "proof-award-regression-${System.nanoTime()}").apply { mkdirs() }
        val isolated = object : ContextWrapper(target) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir() = File(root, "files").apply { mkdirs() }
            override fun getDatabasePath(name: String) = File(root, name)
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
                target.getSharedPreferences("proof-award-fixture-$name", mode)
            override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?) =
                SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name), factory)
            override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?, handler: DatabaseErrorHandler?) =
                SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name).path, factory, handler)
        }
        var checks = 0
        val report = JSONObject().put("isolated_database", true)
        fun verify(ok: Boolean, message: String) { check(ok) { message }; checks++ }
        var db: StrictRecordsLocalDb? = null
        try {
            val local = StrictRecordsLocalDb(isolated); db = local
            val store = local.writableDatabase
            val date = "2026-11-09"
            val activity = "ACT-20261109-1900-HOURLY"
            fun proof(ev: String, act: String = activity) {
                store.execSQL("INSERT OR REPLACE INTO proof_reviews (evidence_id,date,task_code,task_title,status,file_path,submitted_at,points_awarded,activity_id,submission_id) VALUES (?,?, 'HOURLY','Fixture','APPROVED','',?,0,?,?)",
                    arrayOf(ev, date, "$date 18:59:00", act, "sub-$ev"))
            }
            fun values(id: String, pts: Int, ev: String, act: String = activity, dev: Boolean = false) = ContentValues().apply {
                put("event_id", id); put("date", date); put("is_dev_mode", if (dev) 1 else 0)
                put("timestamp", "$date 19:00:00"); put("event_type", "PROOF_APPROVED")
                put("description", "Fixture reward"); put("points", pts)
                put("audit_json", JSONObject().put("activity_id", act).put("evidence_id", ev).put("submission_id", "sub-$ev").toString())
            }
            store.execSQL("INSERT INTO scheduled_activities (activity_id,type,date,title,scheduled_time,window_start,window_end,notification_time) VALUES (?,'HOURLY',?,'Fixture','19:00','18:50','19:10','18:50')", arrayOf(activity,date))
            proof("local"); proof("remote")
            verify(ProofAwardLedger.insertOnce(store, values("local7",7,"local")) != -1L, "First local credit missing")
            verify(ProofAwardLedger.insertOnce(store, values("remote8",8,"remote")) == -1L, "Second agent credited the same activity")
            local.applyHourlySyncResult(activity, JSONObject().put("accepted",true).put("status","APPROVED").put("points",8).put("evidence_id","remote"))
            local.applyHourlySyncResult(activity, JSONObject().put("accepted",true).put("status","PROCESSING"))
            verify(local.getScore(date,false)==7, "Sync changed committed +7 or used today's date")
            store.rawQuery("SELECT status,points FROM scheduled_activities WHERE activity_id=?",arrayOf(activity)).use {
                verify(it.moveToFirst() && it.getString(0)=="VERIFIED" && it.getInt(1)==7, "Pending echo downgraded the completed activity")
            }
            // Reproduce the old two-evidence bug directly, then verify append-only, restart-safe correction.
            store.insertOrThrow("score_events",null,values("legacy8",8,"remote"))
            val originalRows = store.rawQuery("SELECT event_id,points,audit_json FROM score_events ORDER BY event_id",null).use { c -> buildString { while(c.moveToNext())append(c.getString(0)).append(c.getInt(1)).append(c.getString(2)) } }
            verify(local.getScore(date,false)==15,"Legacy fixture did not reproduce +7/+8")
            verify(local.reconcileDuplicateProofAwards(date)==1,"Duplicate was not corrected exactly once")
            verify(local.getScore(date,false)==7,"Reconciliation did not retain original +7")
            verify(local.reconcileDuplicateProofAwards(date)==0,"Repeated repair deducted twice")
            val unchanged = store.rawQuery("SELECT event_id,points,audit_json FROM score_events WHERE event_type='PROOF_APPROVED' ORDER BY event_id",null).use { c -> buildString { while(c.moveToNext())append(c.getString(0)).append(c.getInt(1)).append(c.getString(2)) } }
            verify(originalRows==unchanged,"Original history was edited or deleted")
            verify(local.getDayState(date,false).optInt("penalty_points")==0,"Correction was counted as a discipline penalty")
            verify(ProofAwardLedger.isReversed(store,"legacy8"),"Duplicate receipt did not identify its reversal")
            verify(!ProofAwardLedger.isReversed(store,"local7"),"Original receipt was reversed")
            val envelope = JSONObject(local.buildAuthoritativeLedgerSnapshot(date).getString("payload_json"))
            verify(envelope.getInt("confirmed_score")==7,"Cloud/Windows snapshot still double counts")
            verify(ProofAwardLedger.insertOnce(store, values("demo7",7,"local",dev=true)) != -1L,"Demo namespace collided with real points")
            proof("other","OTHER");verify(ProofAwardLedger.insertOnce(store,values("other7",7,"other","OTHER")) != -1L,"Unrelated activity was suppressed")
            proof("race","RACE")
            val pool = Executors.newFixedThreadPool(2); val start = CountDownLatch(1)
            val attempts = (0..1).map { n -> pool.submit<Long> { start.await();ProofAwardLedger.insertOnce(store,values("race$n",8,"race","RACE")) } }
            start.countDown();val inserted = attempts.count { it.get(15,TimeUnit.SECONDS) != -1L };pool.shutdown()
            verify(inserted==1,"Concurrent callbacks both committed")
            local.close(); db=null
            val reopened = StrictRecordsLocalDb(isolated);db=reopened
            verify(reopened.reconcileDuplicateProofAwards(date)==0,"Restart repeated a correction")
            verify(reopened.getScore(date,false)==22,"Restart changed canonical awards")
            verify(LedgerSyncRules.sha256(liveLedger())==before,"Real phone ledger changed during isolated test")
            report.put("checks_passed",checks).put("user_ledger_unchanged",true).put("legacy_activity_net_points",7)
            File(target.filesDir,"proof_award_regression.json").writeText(report.toString(2))
            i.finish(Activity.RESULT_OK,Bundle().apply { putString("proof_award_regression",report.toString()) })
        } catch (e: Throwable) {
            report.put("checks_passed",checks).put("error",e.stackTraceToString())
            File(target.filesDir,"proof_award_regression.json").writeText(report.toString(2))
            i.finish(Activity.RESULT_CANCELED,Bundle().apply { putString("error",e.stackTraceToString()) })
        } finally { db?.close(); root.deleteRecursively() }
    }
}
