package com.strictrecords.app

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Explicit debug-only layout test. It does not open the application database. */
class CapturePageTestActivity: Activity() {
    lateinit var scroll: ScrollView
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val root=FrameLayout(this).apply {setBackgroundColor(Color.rgb(11,17,23))}
        val shell=LinearLayout(this).apply {orientation=LinearLayout.VERTICAL}
        fun label(s: String,color: Int,height: Int)=TextView(this).apply {
            text=s;textSize=20f;setTextColor(Color.WHITE);setBackgroundColor(color);gravity=Gravity.CENTER
            layoutParams=LinearLayout.LayoutParams(-1,(height*resources.displayMetrics.density).toInt())
        }
        shell.addView(label("CAPTURE TEST · fixed header",Color.rgb(30,70,100),72))
        scroll=ScrollView(this)
        val content=LinearLayout(this).apply {orientation=LinearLayout.VERTICAL}
        repeat(18){i->content.addView(label("TEST section ${i+1} of 18",if(i%2==0)Color.rgb(25,45,55) else Color.rgb(40,65,65),130))}
        content.addView(label("END OF COMPLETE PAGE",Color.rgb(150,70,20),90))
        scroll.addView(content);shell.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        shell.addView(label("CAPTURE TEST · fixed footer",Color.rgb(30,70,100),62))
        root.addView(shell);setContentView(root);FullPageCapture.attach(this,root,scroll) {"CaptureProbe"}
    }
}
