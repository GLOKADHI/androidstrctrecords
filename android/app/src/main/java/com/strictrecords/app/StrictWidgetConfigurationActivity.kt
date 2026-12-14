@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.*
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** Shared settings gallery and launcher configuration. Does not change any business settings. */
class StrictWidgetConfigurationActivity : Activity() {
    private var id = AppWidgetManager.INVALID_APPWIDGET_ID
    private lateinit var body: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var selectedPreview: FrameLayout
    private lateinit var optionPanel: LinearLayout
    private lateinit var previewCardWrap: LinearLayout
    private lateinit var previewExpandBtn: TextView
    private var previewExpanded = false
    private val placedPanel get() = placedPanelRef
    private var placedPanelRef: LinearLayout? = null
    private val galleryPreviews = linkedMapOf<StrictWidgetKind,FrameLayout>()
    private var loading = false
    private var saving = false
    private var snapshot = StrictWidgetSnapshot(org.json.JSONObject(),true)
    private var selected = StrictWidgetOptions(StrictWidgetKind.S1)
    private var selectedFallback = StrictWidgetKind.S1
    private val bgHex = "#071B13"
    private val cardHex = "#102B20"
    private val borderHex = "#2D5240"
    private val goldHex = "#D4B56B"
    private val sageHex = "#A6D69A"
    private val ink = Color.parseColor("#F5EFE3")
    private val gold = Color.parseColor("#D4B56B")
    private val muted = Color.parseColor("#C2CCBE")
    private fun dp(n: Int) = (resources.displayMetrics.density*n).toInt()
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setResult(RESULT_CANCELED)
        id=intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID,AppWidgetManager.INVALID_APPWIDGET_ID)
        if(intent.action == AppWidgetManager.ACTION_APPWIDGET_CONFIGURE && id == AppWidgetManager.INVALID_APPWIDGET_ID) { finish(); return }
        if(id != AppWidgetManager.INVALID_APPWIDGET_ID) {
            val fallback=StrictWidgetUpdates.defaultKind(this,id) ?: run { finish(); return }
            selectedFallback=fallback
            selected=StrictWidgetStore(this).load(id,fallback)
        }
        if(state != null) {
            selected=StrictWidgetStore.decode(state.getString("draft"),selected.kind)
            if(id >= 0) selected=selected.forProvider(selectedFallback)
        }
        window.statusBarColor=Color.parseColor(bgHex)
        window.navigationBarColor=Color.parseColor(bgHex)
        body=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setPadding(dp(18),dp(16),dp(18),dp(24)); setBackgroundColor(Color.parseColor(bgHex)) }
        scroll=ScrollView(this).apply { isFillViewport=true; addView(body) }
        setContentView(scroll)
        render()
        val savedScroll=state?.getInt("scroll_y") ?: 0
        scroll.post { scroll.scrollTo(0,savedScroll) }
    }
    override fun onResume() {
        super.onResume()
        if(!::body.isInitialized) return
        refreshPlacedWidgets()
        if(loading) return
        loading=true
        StrictWidgetUpdates.worker.execute {
            val loaded=runCatching {
                StrictWidgetRepository.invalidate()
                StrictWidgetRepository.load(applicationContext)
            }.getOrNull()
            runOnUiThread {
                loading=false
                if(!isFinishing && !isDestroyed && loaded != null) {
                    snapshot=loaded
                    updatePreview(selectedPreview,selected)
                    galleryPreviews.forEach { (kind,holder) -> updatePreview(holder,StrictWidgetOptions(kind)) }
                }
            }
        }
    }
    override fun onSaveInstanceState(out: Bundle) {
        out.putString("draft",StrictWidgetStore.encode(selected))
        if(::scroll.isInitialized) out.putInt("scroll_y",scroll.scrollY)
        super.onSaveInstanceState(out)
    }
    private fun cardSurface(fillHex: String = cardHex, strokeHex: String = borderHex, radiusDp: Int = 16) =
        GradientDrawable().apply {
            setColor(Color.parseColor(fillHex))
            setStroke(dp(1), Color.parseColor(strokeHex))
            cornerRadius = dp(radiusDp).toFloat()
        }
    private fun label(text: String, size: Float=14f, color: Int=ink) = TextView(this).apply {
        this.text=text; textSize=size; setTextColor(color); setPadding(0,dp(4),0,dp(4))
    }
    private fun button(text: String, primary: Boolean = true, action: () -> Unit) = Button(this).apply {
        this.text=text; isAllCaps=false
        setTextColor(if (primary) Color.parseColor("#071B13") else ink)
        setTypeface(typeface, Typeface.BOLD)
        background=GradientDrawable().apply {
            setColor(Color.parseColor(if (primary) sageHex else cardHex))
            if (!primary) setStroke(dp(1), Color.parseColor(borderHex))
            cornerRadius=dp(12).toFloat()
        }
        layoutParams=LinearLayout.LayoutParams(-1,-2).apply { topMargin=dp(8); bottomMargin=dp(4) }
        setPadding(dp(14),dp(11),dp(14),dp(11)); setOnClickListener { action() }
    }
    private fun preview(options: StrictWidgetOptions): FrameLayout {
        val holder=FrameLayout(this)
        updatePreview(holder,options)
        return holder
    }
    private fun updatePreview(holder: FrameLayout, options: StrictWidgetOptions) {
        val small=options.kind.name.startsWith("S")
        val large=options.kind.name.startsWith("L")
        val widthDp=if(small) (if (previewExpanded) 204 else 172) else (resources.displayMetrics.widthPixels/resources.displayMetrics.density).toInt()-56
        val heightDp=when {
            large -> if (previewExpanded) 380 else 300
            small -> if (previewExpanded) 186 else 148
            else -> if (previewExpanded) 216 else 176
        }
        val lp=LinearLayout.LayoutParams(if(small) dp(widthDp) else -1,dp(heightDp)).apply {
            topMargin=dp(6); bottomMargin=dp(6)
            if (small) gravity = android.view.Gravity.CENTER_HORIZONTAL
        }
        holder.layoutParams=lp
        holder.removeAllViews()
        runCatching {
            val view=StrictWidgetRenderer.render(this,id,options,snapshot,widthDp,heightDp).apply(this,holder)
            view.findViewById<View>(R.id.sw_root)?.apply { setOnClickListener(null); isClickable=false }
            holder.addView(view)
        }
            .onFailure { holder.addView(label("Preview unavailable · Saved data will refresh on add")) }
    }
    private fun toggle(text: String, checked: Boolean, update: (Boolean) -> Unit) = CheckBox(this).apply {
        this.text=text
        setTextColor(ink)
        textSize = 14f
        isChecked=checked
        setPadding(dp(8), dp(8), dp(8), dp(8))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            buttonTintList = android.content.res.ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(Color.parseColor(sageHex), Color.parseColor(muted.let { "#8FA899" }))
            )
        }
        setOnCheckedChangeListener { _,value -> update(value); updatePreview(selectedPreview,selected); updateDependentOptions() }
    }
    private fun updateDependentOptions() {
        val categories=optionPanel.findViewWithTag<CheckBox>("widget_categories")
        categories?.apply { isEnabled=selected.details; alpha=if(isEnabled) 1f else .5f }
    }
    private fun renderOptions() {
        optionPanel.removeAllViews()
        val detailsLabel=when(selected.kind.domain) {
            "tasks" -> if(selected.kind.name.startsWith("S")) "Show submission window" else "Show task details / timeline"
            "points" -> "Show ledger and reward details"
            else -> "Show permission and connection details"
        }
        optionPanel.addView(toggle(detailsLabel,selected.details) { selected=selected.copy(details=it) })
        if(selected.kind in setOf(StrictWidgetKind.M2,StrictWidgetKind.L2)) {
            optionPanel.addView(toggle("Show category summaries",selected.categories) { selected=selected.copy(categories=it) }.apply { tag="widget_categories" })
        }
        if(selected.kind.domain == "points") optionPanel.addView(toggle("Show score progress",selected.progress) { selected=selected.copy(progress=it) })
        if(!selected.kind.name.startsWith("S")) optionPanel.addView(toggle("Compact presentation",selected.compact) { selected=selected.copy(compact=it) })
        optionPanel.addView(toggle("Light theme",selected.light) { selected=selected.copy(light=it) })
        if(selected.kind == StrictWidgetKind.L3) optionPanel.addView(toggle("Show battery percentage",selected.battery) { selected=selected.copy(battery=it) })
        updateDependentOptions()
    }
    private fun refreshPlacedWidgets() {
        val panel=placedPanel ?: return
        panel.removeAllViews()
        val placed=runCatching { StrictWidgetUpdates.instances(this) }.getOrDefault(emptyMap())
        if(placed.isEmpty()) panel.addView(label("No widgets placed yet",13f,muted))
        placed.forEach { (widgetId,fallback) ->
            val options=StrictWidgetStore(this).load(widgetId,fallback)
            panel.addView(button("#${widgetId} · ${options.kind.label}", primary = false) {
                startActivity(Intent(this,StrictWidgetConfigurationActivity::class.java).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID,widgetId))
            })
        }
    }
    private fun render() {
        body.removeAllViews()
        body.addView(label("◆ STRICTROUTINES WIDGETS",12f,gold).apply { setTypeface(typeface,Typeface.BOLD); letterSpacing = 0.06f })
        body.addView(label(if(id < 0) "Home-screen widgets" else "Configure widget #$id",22f).apply { setTypeface(typeface,Typeface.BOLD) })
        body.addView(label("Preview uses your saved ledger & schedule data. Background refresh follows Android widget intervals.",12.5f,muted))

        val selectorRow = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardSurface()
            setPadding(dp(14), dp(10), dp(14), dp(10))
            layoutParams = LinearLayout.LayoutParams(-1,-2).apply { topMargin = dp(8); bottomMargin = dp(10) }
        }
        selectorRow.addView(label("Widget Style", 11.5f, gold).apply { setTypeface(typeface, Typeface.BOLD); setPadding(0,0,0,dp(4)) })
        val kinds=StrictWidgetKind.values().filter { id < 0 || it.cells == selectedFallback.cells }
        val selector=Spinner(this).apply {
            adapter = object : ArrayAdapter<String>(
                this@StrictWidgetConfigurationActivity,
                android.R.layout.simple_spinner_item,
                kinds.map { "${it.name} · ${it.label} (${it.cells})" }
            ) {
                override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                    return (super.getView(position, convertView, parent) as TextView).apply {
                        setTextColor(ink)
                        textSize = 14f
                        setPadding(0, dp(4), dp(8), dp(4))
                    }
                }
                override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View {
                    return (super.getDropDownView(position, convertView, parent) as TextView).apply {
                        setBackgroundColor(Color.parseColor(cardHex))
                        setTextColor(ink)
                        textSize = 14f
                        setPadding(dp(14), dp(12), dp(14), dp(12))
                    }
                }
            }
            setSelection(kinds.indexOf(selected.kind).coerceAtLeast(0))
            onItemSelectedListener=object: AdapterView.OnItemSelectedListener {
                override fun onNothingSelected(parent: AdapterView<*>?) {}
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, itemId: Long) {
                    if(selected.kind != kinds[position]) {
                        selected=selected.copy(kind=kinds[position])
                        updatePreview(selectedPreview,selected)
                        renderOptions()
                    }
                }
            }
        }
        selectorRow.addView(selector)
        body.addView(selectorRow)

        previewCardWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardSurface("#0A2017", borderHex, 16)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(-1,-2).apply { bottomMargin = dp(10) }
        }
        val previewHdr = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        previewHdr.addView(label("Live preview · Saved data (${snapshot.score ?: "—"} pts · ${snapshot.tasks.size} tasks)",11.5f,muted).apply {
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        previewExpandBtn = TextView(this).apply {
            text = if (previewExpanded) "Compact ▴" else "Expand ▾"
            textSize = 11.5f
            setTextColor(gold)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(8), dp(4), dp(4), dp(4))
            setOnClickListener {
                previewExpanded = !previewExpanded
                text = if (previewExpanded) "Compact ▴" else "Expand ▾"
                updatePreview(selectedPreview, selected)
            }
        }
        previewHdr.addView(previewExpandBtn)
        previewCardWrap.addView(previewHdr)
        selectedPreview=preview(selected).apply { tag="widget_selected_preview" }
        previewCardWrap.addView(selectedPreview)
        body.addView(previewCardWrap)

        optionPanel=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL
            background = cardSurface()
            setPadding(dp(14), dp(8), dp(14), dp(8))
            layoutParams = LinearLayout.LayoutParams(-1,-2).apply { bottomMargin = dp(12) }
        }
        body.addView(optionPanel)
        renderOptions()
        if(id >= 0) {
            val btnBar = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) }
            }
            btnBar.addView(button("Cancel", primary = false) { finish() }.apply {
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(8) }
            })
            btnBar.addView(button("Save widget", primary = true) {
                if(saving) return@button
                if(StrictWidgetUpdates.defaultKind(this,id)==null) { finish(); return@button }
                saving=true
                StrictWidgetStore(this).save(id,selected)
                StrictWidgetUpdates.worker.execute {
                    runCatching { StrictWidgetUpdates.refresh(applicationContext,intArrayOf(id)) }
                    runOnUiThread { if(!isDestroyed) { setResult(RESULT_OK,Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID,id)); finish() } }
                }
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, -2, 1.3f)
            })
            body.addView(btnBar)
        } else {
            body.addView(button("Add to Home Screen", primary = true) { pin() })
            body.addView(label("Manual add: touch and hold an empty area of your home screen → Widgets → StrictRoutines → choose a size → drag it onto your home screen.",12.5f,muted))
            body.addView(label("Placed widgets",18f))
            placedPanelRef=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; tag="widget_placed_instances" }
            body.addView(placedPanelRef)
            refreshPlacedWidgets()
            body.addView(button("Reset Widget Settings", primary = false) {
                AlertDialog.Builder(this).setTitle("Reset widget preferences?")
                    .setMessage("Restores widget appearance and content defaults. Scores, tasks, evidence and other app settings are preserved.")
                    .setNegativeButton("Cancel",null).setPositiveButton("Reset") { _,_ ->
                        StrictWidgetStore(this).reset(); selected=StrictWidgetOptions(selected.kind)
                        StrictWidgetUpdates.request(this)
                        updatePreview(selectedPreview,selected); renderOptions(); refreshPlacedWidgets()
                    }.show()
            })
            body.addView(label("Gallery · Small / Medium / Large",18f))
            StrictWidgetKind.values().forEach { kind ->
                body.addView(label("${kind.name} · ${kind.label} · ${kind.cells}",14f,gold))
                val holder=preview(StrictWidgetOptions(kind)).apply { tag="widget_gallery_${kind.name}" }
                galleryPreviews[kind]=holder
                body.addView(holder)
            }
        }
    }
    private fun pin() {
        runCatching { requestPin() }.onFailure {
            Toast.makeText(this,"Could not open the launcher request. Add StrictRoutines from your home screen's Widgets picker.",Toast.LENGTH_LONG).show()
        }
    }
    private fun requestPin() {
        val manager=AppWidgetManager.getInstance(this)
        if(Build.VERSION.SDK_INT < 26 || !manager.isRequestPinAppWidgetSupported) {
            Toast.makeText(this,"Use your home screen's Widgets picker; this launcher does not support pin requests.",Toast.LENGTH_LONG).show(); return
        }
        val token=UUID.randomUUID().toString()
        val callback=Intent(this,StrictWidgetPinReceiver::class.java).apply {
            data=Uri.parse("strictroutines://widget-pin/$token")
            putExtra("options",StrictWidgetStore.encode(selected))
        }
        // Mutable only so the launcher can fill in the new ID; explicit non-exported receiver.
        val flags=PendingIntent.FLAG_ONE_SHOT or (if(Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
        val pending=PendingIntent.getBroadcast(this,0,callback,flags)
        val component=ComponentName(this,StrictWidgetUpdates.providers.getValue(selected.kind))
        val accepted=manager.requestPinAppWidget(component,Bundle().apply {
            putParcelable(AppWidgetManager.EXTRA_APPWIDGET_PREVIEW,StrictWidgetRenderer.render(this@StrictWidgetConfigurationActivity,0,selected,snapshot))
        },pending)
        Toast.makeText(this,if(accepted) "Request sent. Confirm placement in your launcher." else "Launcher declined. Use the Widgets picker.",Toast.LENGTH_LONG).show()
    }
}

class StrictWidgetPinReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id=intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID,AppWidgetManager.INVALID_APPWIDGET_ID)
        val fallback=StrictWidgetUpdates.defaultKind(context,id) ?: return
        StrictWidgetStore(context).save(id,StrictWidgetStore.decode(intent.getStringExtra("options"),fallback).forProvider(fallback))
        val pending=goAsync()
        val released=AtomicBoolean(false)
        val handler=Handler(Looper.getMainLooper())
        val release=Runnable { if(released.compareAndSet(false,true)) pending.finish() }
        handler.postDelayed(release,8_000L)
        StrictWidgetUpdates.worker.execute {
            try { runCatching { StrictWidgetUpdates.refresh(context,intArrayOf(id)) } }
            finally { handler.removeCallbacks(release); release.run() }
        }
        Toast.makeText(context,"Widget placement confirmed by launcher",Toast.LENGTH_SHORT).show()
    }
}
