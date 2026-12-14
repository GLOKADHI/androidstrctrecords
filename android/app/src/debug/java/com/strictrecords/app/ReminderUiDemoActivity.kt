package com.strictrecords.app

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** Debug-only reminder presentation. No DB, scheduler, sync, permission or ledger changes. */
class ReminderUiDemoActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private val preferencePrefix = "reminder-ui-demo-${UUID.randomUUID()}-"
    private val preferenceNames = linkedSetOf<String>()
    private var startedElapsed = 0L
    private var baseNow = 0L
    private var opensAt = 0L
    private var closesAt = 0L
    private var autoClosesAt = 0L
    private var closeReason = "host_destroyed"
    var openCount = 0
        private set
    var dismissCount = 0
        private set
    internal lateinit var card: StrictBotReminderCardView
        private set
    private lateinit var fixtureStatus: TextView

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun now() = baseNow + (SystemClock.elapsedRealtime() - startedElapsed)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        startedElapsed = SystemClock.elapsedRealtime()
        baseNow = System.currentTimeMillis()
        val remaining = intent.getLongExtra("remaining_ms", 60_000L).coerceIn(0L, 3_600_000L)
        val duration = intent.getLongExtra("window_ms", 3_600_000L).coerceIn(60_000L, 86_400_000L)
        opensAt = baseNow + remaining
        closesAt = opensAt + duration
        autoClosesAt = startedElapsed + intent.getLongExtra("auto_close_ms", 20_000L).coerceIn(1_000L, 120_000L)
        val name = intent.getStringExtra("activity_name")?.take(200)?.takeIf { it.isNotBlank() }
            ?: "Hourly Discipline Check"
        val previewContext = object : ContextWrapper(this) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                val isolatedName = preferencePrefix + name
                preferenceNames += isolatedName
                return baseContext.getSharedPreferences(isolatedName, mode)
            }
        }
        // Match the initial saved preference, then isolate all button toggles to the fixture.
        previewContext.getSharedPreferences("strictbot_popup", MODE_PRIVATE).edit()
            .putBoolean("voice_enabled", StrictBotPopupSpeech.isVoiceEnabled(this)).commit()
        card = StrictBotReminderCardView(
            context = previewContext,
            message = "Next activity opens in 1 minute. $name.",
            eventKey = "reminder-ui-demo:$startedElapsed",
            schedule = ReminderSchedule(name, opensAt, closesAt),
            now = { now() },
            onOpen = {
                openCount++
                fixtureStatus.text = "Preview only · Open task callback: $openCount"
                saveReport()
                main.postDelayed({ if (!isFinishing && !isDestroyed) card.resetOpenPending() }, 700L)
            },
            onDismiss = {
                dismissCount++
                closeReason = "dismiss_button"
                saveReport()
                finish()
            }
        )
        card.announcement.setAutoSpeak(false)
        val surface = RestrictionPopupSurface(this, card)
        fixtureStatus = TextView(this).apply {
            text = "Preview only · No task or score changes"
            textSize = 10f
            setTextColor(Color.parseColor("#A7B6C8"))
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(4), dp(8), dp(4))
            importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_YES
        }
        // Keep fixture diagnostics outside the scrollable card, never over an action.
        val host = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            setBackgroundColor(Color.parseColor("#0D141E"))
            addView(surface, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(fixtureStatus, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        setContentView(host)
        main.post(object : Runnable {
            override fun run() {
                if (isFinishing || isDestroyed) return
                card.refreshCountdown()
                if (SystemClock.elapsedRealtime() >= autoClosesAt) {
                    closeReason = "automatic_fixture_expiry"
                    saveReport()
                    finish()
                } else main.postDelayed(this, 250L)
            }
        })
    }

    private fun saveReport() {
        val result = JSONObject()
            .put("fixture", "debug-only actual reminder component")
            .put("device", android.os.Build.MODEL)
            .put("sdk", android.os.Build.VERSION.SDK_INT)
            .put("open_callbacks", openCount)
            .put("dismiss_callbacks", dismissCount)
            .put("close_reason", closeReason)
            .put("elapsed_ms", SystemClock.elapsedRealtime() - startedElapsed)
            .put("schedule_start_ms", opensAt)
            .put("schedule_end_ms", closesAt)
            .put("database_writes", false)
            .put("scheduler_changes", false)
            .put("voice_preferences", "fixture-isolated; user preference unchanged")
            .put("navigation", "synthetic callback only; no real task opened")
        File(cacheDir, "reminder-ui-demo").apply { mkdirs() }
            .resolve("report.json").writeText(result.toString(2))
    }

    override fun onPause() {
        if (::card.isInitialized) card.announcement.pauseSpeech()
        super.onPause()
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        if (::card.isInitialized) card.announcement.releaseSpeech()
        saveReport()
        preferenceNames.forEach { deleteSharedPreferences(it) }
        super.onDestroy()
    }
}
