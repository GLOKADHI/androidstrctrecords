package com.strictrecords.app

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Bundle
import android.os.SystemClock
import android.provider.MediaStore
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.json.JSONObject
import java.io.File

object PageCaptureDeviceRegression {
    fun run(inst: Instrumentation) {
        val report=JSONObject().put("test","full_page_capture").put("production_session_started",false)
        var activity: CapturePageTestActivity?=null
        try {
            activity=inst.startActivitySync(Intent().setClassName(inst.targetContext.packageName,CapturePageTestActivity::class.java.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as CapturePageTestActivity
            inst.waitForIdleSync()
            inst.runOnMainSync {
                activity.scroll.scrollTo(0,350)
                fun find(view: View): TextView? {
                    if(view is TextView && view.contentDescription=="Capture complete StrictRecords page")return view
                    if(view is ViewGroup)for(i in 0 until view.childCount)find(view.getChildAt(i))?.let {return it}
                    return null
                }
                check(find(activity.window.decorView)?.performClick()==true)
            }
            val until=SystemClock.elapsedRealtime()+45000L
            var uri: android.net.Uri?=null
            while(SystemClock.elapsedRealtime()<until && uri==null) {
                inst.targetContext.contentResolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    arrayOf(MediaStore.Images.Media._ID),"${MediaStore.Images.Media.DISPLAY_NAME} LIKE ? AND ${MediaStore.Images.Media.IS_PENDING}=0",
                    arrayOf("StrictRecords-CaptureProbe-%"),"${MediaStore.Images.Media._ID} DESC")?.use {c->
                    if(c.moveToFirst())uri=android.content.ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,c.getLong(0))
                }
                if(uri==null)SystemClock.sleep(200)
            }
            val imageUri=uri ?: error("No complete image was saved")
            val file=File(inst.targetContext.filesDir,"full-page-capture-verification.png")
            inst.targetContext.contentResolver.openInputStream(imageUri)!!.use {input->file.outputStream().use {input.copyTo(it)}}
            val bounds=BitmapFactory.Options().apply {inJustDecodeBounds=true};BitmapFactory.decodeFile(file.path,bounds)
            check(bounds.outWidth>0 && bounds.outHeight>4000) {"Only the viewport was captured"}
            inst.runOnMainSync {check(activity.scroll.scrollY==350);report.put("scroll_restored",activity.scroll.scrollY)}
            report.put("width",bounds.outWidth).put("height",bounds.outHeight).put("image",file.name).put("passed",true)
            File(inst.targetContext.filesDir,"full-page-capture-verification.json").writeText(report.toString(2))
            inst.finish(Activity.RESULT_OK,Bundle().apply {putString("report",report.toString())})
        } catch(e: Throwable) {
            report.put("passed",false).put("error",e.stackTraceToString())
            File(inst.targetContext.filesDir,"full-page-capture-verification.json").writeText(report.toString(2))
            inst.finish(Activity.RESULT_CANCELED,Bundle().apply {putString("report",report.toString())})
        } finally {
            File(inst.targetContext.filesDir,"full-page-capture-verification.json").writeText(report.toString(2))
            activity?.let {host->inst.runOnMainSync {host.finish()}}
        }
    }
}
