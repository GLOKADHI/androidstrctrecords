package com.strictrecords.app

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.TextView
import org.json.JSONObject
import java.io.File

/** Opens the real dialog; never selects apps, grants access, or invokes consent/stop actions. */
object AppMonitoringUiRegression {
    fun run(i: Instrumentation) {
        val host = i.startActivitySync(Intent().setClassName(i.targetContext.packageName,
            "com.strictrecords.app.MainActivity").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val beforeConsent=TargetAppMonitoringPolicy.hasUsageConsent(host)
        val beforeTargets=TargetAppMonitoringPolicy.selectedTargetIds(host)
        val beforeUsage=HardwareDeviceVerifier.hasUsageStatsPermission(host)
        val report=JSONObject()
        fun nodes(v: View): List<View> = listOf(v)+(if(v is ViewGroup) (0 until v.childCount).flatMap {nodes(v.getChildAt(it))} else emptyList())
        fun saveScreenshot(name: String) {
            val image=i.uiAutomation.takeScreenshot() ?: error("Screen capture unavailable")
            File(host.filesDir,name).outputStream().use {image.compress(Bitmap.CompressFormat.PNG,100,it)}
            image.recycle()
        }
        try {
            lateinit var dialog: android.app.Dialog
            i.runOnMainSync {dialog=DisciplinePermissionManager.showTargetAppMonitoringSettings(host)}
            i.waitForIdleSync();SystemClock.sleep(1200)
            val root=dialog.window?.decorView ?: error("Dialog window missing")
            saveScreenshot("monitoring-ui-1.18.28.png")
            run {
                val views=nodes(root)
                val title=views.filterIsInstance<TextView>().first {it.text.toString()=="App monitoring"}
                val agree=views.filterIsInstance<TextView>().first {it.text.toString()=="Agree & continue"}
                check(title.isShown && agree.isShown) {"Title or consent action hidden"}
                val pos=IntArray(2);agree.getLocationOnScreen(pos)
                check(pos[1]>=0 && pos[1]+agree.height<=host.resources.displayMetrics.heightPixels) {"Consent footer outside screen"}
                val selected=views.filterIsInstance<CheckBox>().count {it.isEnabled && it.isChecked}
                report.put("app_rows",views.filterIsInstance<CheckBox>().size).put("checked_rows",selected).put("footer_in_bounds",true)
                val toggle=views.filterIsInstance<TextView>().first {it.text.toString().startsWith("How monitoring & permissions work")}
                i.runOnMainSync {toggle.performClick()};i.waitForIdleSync()
                check(toggle.contentDescription.toString().endsWith("expanded")) {"Permission explanation did not expand"}
                i.runOnMainSync {toggle.performClick()};i.waitForIdleSync()
                check(toggle.contentDescription.toString().endsWith("collapsed")) {"Permission explanation did not collapse"}
                report.put("details_toggle",true)
            }
            check(TargetAppMonitoringPolicy.hasUsageConsent(host)==beforeConsent)
            check(TargetAppMonitoringPolicy.selectedTargetIds(host)==beforeTargets)
            check(HardwareDeviceVerifier.hasUsageStatsPermission(host)==beforeUsage)
            report.put("consent_unchanged",true).put("selected_targets_unchanged",true).put("usage_permission_unchanged",true)
            File(host.filesDir,"monitoring-ui-regression.json").writeText(report.toString(2))
            i.finish(Activity.RESULT_OK,Bundle().apply {putString("monitoring_ui",report.toString())})
        } catch(e: Throwable) {
            // Capture failures do not grant or change access.
            report.put("error",e.stackTraceToString())
            File(host.filesDir,"monitoring-ui-regression.json").writeText(report.toString(2))
            i.finish(Activity.RESULT_CANCELED,Bundle().apply {putString("error",e.stackTraceToString())})
        }
    }
}
