@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.Activity
import android.app.KeyguardManager
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.WindowManager

/** OS-delivered scheduled alarm surface. It never dismisses authentication itself. */
class StrictBotReminderActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private var bot: StrictBotAnnouncementView? = null
    private var reminderCard: StrictBotReminderCardView? = null
    private var eventKey = ""
    private var expires = 0L
    override fun onCreate(state: Bundle?) { super.onCreate(state); present(intent) }
    override fun onNewIntent(next: Intent?) {
        super.onNewIntent(next)
        if (next != null) { setIntent(next); present(next) }
    }

    private fun present(source: Intent) {
        if (ExamProtectionManager.isSuspended(this) || FamilyModeManager.isFamilyModeActive(this)) { finish(); return }
        main.removeCallbacksAndMessages(null)
        bot?.releaseSpeech()
        val created = source.getLongExtra("CREATED_ELAPSED", -1L)
        expires = source.getLongExtra("EXPIRES_ELAPSED", -1L)
        if (!BotReminderLaunchPolicy.isFresh(created, expires, SystemClock.elapsedRealtime()) ||
            FinancialSafePause.isPauseActive(this)) { finish(); return }
        val id = source.getStringExtra("ACTIVITY_ID").orEmpty()
        val db = StrictRecordsLocalDb.getInstance(this)
        val mode = source.getStringExtra("MODE").orEmpty()
        if (id.isNotBlank() || mode == "GYM_TIME") {
            val task = runCatching { db.getDailyActivities(db.nowDate()).firstOrNull {
                it.activityId == id || (id == "ACT-WAKEUP" && it.type == "WAKE_UP") ||
                    (id.isBlank() && mode == "GYM_TIME" && it.type == "GYM")
            } }.getOrNull()
            if (task == null || task.status in listOf("SUBMITTED", "VALIDATING", "VERIFIED", "APPROVED", "COMPLETED", "EXCUSED", "CANCELLED", "SKIPPED")) {
                finish(); return
            }
            if (db.authoritativeNowMs() >= db.parseIsoToMs(task.windowEnd)) { finish(); return }
        }
        if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true) }
        else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        eventKey = source.getStringExtra("EVENT_KEY").orEmpty()
        val card = StrictBotReminderCardView(
            context = this,
            message = source.getStringExtra("MESSAGE") ?: "A scheduled activity needs your attention.",
            eventKey = eventKey,
            schedule = ReminderScheduleReader.read(this, id, mode),
            now = { db.authoritativeNowMs() },
            allowWhileLocked = true,
            onOpen = { openAfterUnlock(source) },
            onDismiss = { finish() }
        )
        reminderCard = card
        bot = card.announcement
        setContentView(RestrictionPopupSurface(this, card))
        main.postDelayed({ finish() }, (expires - SystemClock.elapsedRealtime()).coerceAtLeast(1L))
    }

    private fun openAfterUnlock(source: Intent) {
        bot?.pauseSpeech()
        val key = eventKey
        val keyguard = getSystemService(KEYGUARD_SERVICE) as KeyguardManager
        val open = {
            if (!isFinishing && !isDestroyed && key == eventKey && SystemClock.elapsedRealtime() < expires) {
                @Suppress("DEPRECATION")
                val pending = if (Build.VERSION.SDK_INT >= 33) source.getParcelableExtra("OPEN_TASK", PendingIntent::class.java)
                    else source.getParcelableExtra<PendingIntent>("OPEN_TASK")
                runCatching { pending?.send() }
                finish()
            }
        }
        if (!keyguard.isKeyguardLocked) open()
        else if (Build.VERSION.SDK_INT >= 26) keyguard.requestDismissKeyguard(this,
            object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() { open() }
                override fun onDismissCancelled() { reminderCard?.resetOpenPending() }
                override fun onDismissError() { reminderCard?.resetOpenPending() }
            })
        else reminderCard?.resetOpenPending()
        // On API 24–25 the normal lock-screen notification remains available
        // after the user unlocks; no deprecated keyguard-disabling API is used.
    }
    override fun onPause() { bot?.pauseSpeech(); bot?.bot?.stopAnimation(); super.onPause() }
    override fun onResume() { super.onResume(); if (SystemClock.elapsedRealtime() >= expires) finish() else bot?.bot?.stopAnimation() }
    override fun onDestroy() { main.removeCallbacksAndMessages(null); bot?.releaseSpeech(); super.onDestroy() }
}
