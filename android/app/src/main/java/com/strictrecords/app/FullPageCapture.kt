@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.Activity
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.min
import kotlin.math.sqrt

/** Captures this Activity's own views only. No screen-recording or overlay permission is used. */
internal object FullPageCapture {
    private val writer=Executors.newSingleThreadExecutor()
    private const val MAX_PIXELS=24_000_000.0

    fun attach(host: Activity, root: FrameLayout, scroll: ScrollView, label: () -> String) {
        val density=host.resources.displayMetrics.density
        fun dp(n: Int)=(n*density).toInt()
        val button=TextView(host).apply {
            text="▣  Capture page";textSize=13f;setTextColor(Color.parseColor("#CDF4DF"))
            setTypeface(typeface,Typeface.BOLD);gravity=Gravity.CENTER;minHeight=dp(48)
            setPadding(dp(16),dp(10),dp(16),dp(10));elevation=dp(8).toFloat()
            background=GradientDrawable().apply {setColor(Color.parseColor("#1B3026"));cornerRadius=dp(26).toFloat();setStroke(dp(1),Color.parseColor("#456054"))}
            contentDescription="Capture complete StrictRecords page";isFocusable=true
        }
        root.addView(button,FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM or Gravity.END).apply {
            marginEnd=dp(16);bottomMargin=dp(100)
        })
        var busy=false
        button.setOnClickListener {
            if(busy)return@setOnClickListener
            if(scroll.childCount==0 || root.width<=0)return@setOnClickListener
            busy=true;button.isEnabled=false
            val originalX=scroll.scrollX;val originalY=scroll.scrollY
            val content=scroll.getChildAt(0)
            val originalHeight=content.height
            var offset=0
            fun restore(ready: Boolean = true) {
                scroll.scrollTo(originalX,originalY);button.text=if(ready) "▣  Capture page" else "Saving image…"
                button.isEnabled=ready;button.visibility=View.VISIBLE;busy=!ready
            }
            fun finish() {
                if(host.isFinishing || host.isDestroyed){restore();return}
                var bitmap: Bitmap?=null
                try {
                    check(content.height==originalHeight) {"Page changed during capture. Please retry."}
                    val rootPos=IntArray(2);val scrollPos=IntArray(2)
                    root.getLocationInWindow(rootPos);scroll.getLocationInWindow(scrollPos)
                    val top=scrollPos[1]-rootPos[1]
                    val left=scrollPos[0]-rootPos[0]
                    val contentHeight=maxOf(content.height,scroll.height)
                    val bottomHeight=(root.height-top-scroll.height).coerceAtLeast(0)
                    val fullHeight=top+contentHeight+bottomHeight
                    val scale=min(1.0,min(sqrt(MAX_PIXELS/(root.width.toDouble()*fullHeight)),30000.0/fullHeight)).toFloat()
                    check(scale*root.width>=240) {"Page is too long for a readable single image. Use a smaller filtered range."}
                    bitmap=Bitmap.createBitmap((root.width*scale).toInt().coerceAtLeast(1),(fullHeight*scale).toInt().coerceAtLeast(1),Bitmap.Config.ARGB_8888)
                    val canvas=Canvas(bitmap);canvas.scale(scale,scale);canvas.drawColor(Color.parseColor("#0B1016"))
                    button.visibility=View.INVISIBLE
                    // The fixed header and bottom navigation appear once; the complete scroll content appears between them.
                    val headerSave=canvas.save();canvas.clipRect(0,0,root.width,top);root.draw(canvas);canvas.restoreToCount(headerSave)
                    val bodySave=canvas.save();canvas.translate(left.toFloat(),top.toFloat())
                    canvas.clipRect(0,0,scroll.width,contentHeight);content.draw(canvas);canvas.restoreToCount(bodySave)
                    val footerSave=canvas.save();canvas.translate(0f,(contentHeight-scroll.height).toFloat())
                    canvas.clipRect(0,top+scroll.height,root.width,root.height);root.draw(canvas);canvas.restoreToCount(footerSave)
                    val output=bitmap;bitmap=null
                    val safeTitle=label().replace(Regex("[^A-Za-z0-9_-]"),"-").take(40)
                    restore(false)
                    Toast.makeText(host,"Saving complete page…",Toast.LENGTH_SHORT).show()
                    writer.execute {
                        try {
                            val name="StrictRecords-$safeTitle-${SimpleDateFormat("yyyyMMdd-HHmmss-SSS",Locale.US).format(Date())}.png"
                            val saved=save(host,output,name)
                            host.runOnUiThread {Toast.makeText(host,saved,Toast.LENGTH_LONG).show()}
                        } catch(e: Exception) {
                            host.runOnUiThread {Toast.makeText(host,"Could not save image: ${e.message}",Toast.LENGTH_LONG).show()}
                        } finally {output.recycle();host.runOnUiThread {restore()}}
                    }
                } catch(e: Throwable) {
                    bitmap?.recycle();restore()
                    Toast.makeText(host,"Capture failed: ${e.message ?: "Not enough memory"}",Toast.LENGTH_LONG).show()
                }
            }
            val step=object: Runnable {
                override fun run() {
                    if(host.isFinishing || host.isDestroyed){restore();return}
                    if(content.height!=originalHeight){restore();Toast.makeText(host,"Page changed; retry capture.",Toast.LENGTH_SHORT).show();return}
                    val maximum=(content.height-scroll.height).coerceAtLeast(0)
                    val next=minOf(offset,maximum)
                    scroll.scrollTo(0,next)
                    button.text="Capturing ${if(maximum==0)100 else next*100/maximum}%"
                    if(next>=maximum){scroll.postOnAnimation {finish()};return}
                    offset+=scroll.height.coerceAtLeast(100)
                    scroll.postOnAnimation(this)
                }
            }
            scroll.postOnAnimation(step)
        }
    }

    private fun save(host: Activity, image: Bitmap, name: String): String {
        if(Build.VERSION.SDK_INT>=29) {
            val values=ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME,name);put(MediaStore.Images.Media.MIME_TYPE,"image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH,Environment.DIRECTORY_PICTURES+"/StrictRecords")
                put(MediaStore.Images.Media.IS_PENDING,1)
            }
            val uri=host.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,values) ?: error("Gallery storage unavailable")
            try {
                host.contentResolver.openOutputStream(uri)?.use {check(image.compress(Bitmap.CompressFormat.PNG,100,it))} ?: error("Unable to open image output")
                values.clear();values.put(MediaStore.Images.Media.IS_PENDING,0);host.contentResolver.update(uri,values,null,null)
            } catch(e: Exception) {host.contentResolver.delete(uri,null,null);throw e}
            return "Complete page saved to Pictures / StrictRecords"
        }
        // Older Android: an app-owned Pictures directory works without broad storage access.
        val directory=File(host.getExternalFilesDir(Environment.DIRECTORY_PICTURES),"StrictRecords").apply {mkdirs()}
        File(directory,name).outputStream().use {check(image.compress(Bitmap.CompressFormat.PNG,100,it))}
        return "Complete page saved to app Pictures / StrictRecords"
    }
}
