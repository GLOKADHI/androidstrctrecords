package com.strictrecords.app

import android.app.Activity
import android.app.Application
import android.app.Instrumentation
import android.app.KeyguardManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Exercises the real reminder Activity and its unchanged PendingIntent/finish path. */
object ReminderHostRegression {
    private const val EXTRA_CASE_NONCE = "REMINDER_HOST_CASE_NONCE"
    private class Capture(val activity: Activity) {
        @Volatile var resumed = false
        @Volatile var destroyed = false
        @Volatile var destroyedAt = 0L
    }
    private class Skip(val reason: String) : RuntimeException(reason)

    fun run(instrumentation: Instrumentation) {
        val context = instrumentation.targetContext
        val application = context.applicationContext as Application
        val directory = File(context.cacheDir, "reminder-host-regression").apply { mkdirs() }
        val captures = ConcurrentHashMap<String, Capture>()
        val ownedPendingIntents = mutableListOf<PendingIntent>()
        val openedActivities = mutableListOf<Activity>()
        val cases = JSONArray()
        val report = JSONObject()
            .put("scope", "Real StrictBotReminderActivity UI, freshness, original PendingIntent navigation, and expiry")
            .put("device", Build.MODEL).put("sdk", Build.VERSION.SDK_INT)
            .put("activity_id", "").put("mode", "UI_VALIDATION")
            .put("test_database_writes", false)
            .put("database_note", "Original host may initialize its existing helper; blank activity ID avoids task generation/query path")
            .put("scheduler_changes", false).put("notification_posts", false)
            .put("proof_or_ledger_writes", false).put("authentication_bypassed", false)
        val lifecycle = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, state: Bundle?) {
                if (activity !is StrictBotReminderActivity) return
                val nonce = activity.intent.getStringExtra(EXTRA_CASE_NONCE).orEmpty()
                if (nonce.isNotEmpty()) captures[nonce] = Capture(activity)
            }
            override fun onActivityResumed(activity: Activity) {
                val nonce = activity.intent?.getStringExtra(EXTRA_CASE_NONCE) ?: return
                captures[nonce]?.resumed = true
            }
            override fun onActivityDestroyed(activity: Activity) {
                val nonce = activity.intent?.getStringExtra(EXTRA_CASE_NONCE) ?: return
                captures[nonce]?.let {
                    it.destroyedAt = SystemClock.elapsedRealtime()
                    it.destroyed = true
                }
            }
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
        }

        fun ensureSafe() {
            val keyguard = context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
            if (keyguard.isKeyguardLocked) throw Skip("KEYGUARD_LOCKED: user unlock required; no authentication bypass attempted")
            if (FinancialSafePause.isPauseActive(context)) throw Skip("FINANCIAL_SAFE_PAUSE: original exclusion remains active")
        }
        fun pending(nonce: String): PendingIntent {
            val probe = Intent(context, ReminderNavigationProbeActivity::class.java)
                .setAction("com.strictrecords.app.REMINDER_UI_PROBE.$nonce")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(ReminderNavigationProbeActivity.EXTRA_NONCE, nonce)
            return PendingIntent.getActivity(context, nonce.hashCode(), probe,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE).also { ownedPendingIntents += it }
        }
        fun reminderIntent(nonce: String, created: Long, expires: Long): Intent =
            Intent(context, StrictBotReminderActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra("ACTIVITY_ID", "").putExtra("MODE", "UI_VALIDATION")
                .putExtra("TITLE", "StrictRoutines reminder UI validation")
                .putExtra("MESSAGE", "Reminder validation. No task, proof or score is being submitted.")
                .putExtra("EVENT_KEY", "reminder-host-validation:$nonce")
                .putExtra("CREATED_ELAPSED", created).putExtra("EXPIRES_ELAPSED", expires)
                .putExtra("OPEN_TASK", pending(nonce))
                .putExtra(EXTRA_CASE_NONCE, nonce)
        fun openFresh(nonce: String, lifetime: Long): Pair<StrictBotReminderActivity, Long> {
            ensureSafe()
            val created = SystemClock.elapsedRealtime()
            val host = instrumentation.startActivitySync(reminderIntent(nonce, created, created + lifetime)) as StrictBotReminderActivity
            openedActivities += host
            instrumentation.waitForIdleSync()
            instrumentation.runOnMainSync {
                check(!host.isFinishing && !host.isDestroyed) { "Fresh host closed before its UI was available" }
                findCard(host.window.decorView).announcement.setAutoSpeak(false)
            }
            return host to created
        }
        fun awaitGone(nonce: String, timeout: Long = 8_000L) {
            await("Host did not finish for $nonce", timeout) {
                val capture = captures[nonce]
                capture?.destroyed == true || capture?.activity?.isDestroyed == true
            }
        }

        try {
            instrumentation.runOnMainSync { application.registerActivityLifecycleCallbacks(lifecycle) }
            ensureSafe()

            val openNonce = UUID.randomUUID().toString()
            val (openHost, _) = openFresh(openNonce, BotReminderLaunchPolicy.DISPLAY_MS)
            instrumentation.runOnMainSync {
                ensureSafe()
                val card = findCard(openHost.window.decorView)
                check(card.openButton.isEnabled) { "Real Open Task button is unexpectedly disabled" }
                card.openButton.performClick()
                card.openButton.performClick()
            }
            await("Original OPEN_TASK PendingIntent did not reach the debug probe", 8_000L) {
                readProbe(directory, openNonce)?.optInt("deliveries") == 1
            }
            awaitGone(openNonce)
            SystemClock.sleep(400L)
            check(readProbe(directory, openNonce)?.optInt("deliveries") == 1) { "Open double-tap delivered navigation more than once" }
            cases.put(JSONObject().put("case", "open_task_real_pending_intent")
                .put("nonce", openNonce).put("probe_deliveries", 1).put("host_finished", true)
                .put("double_tap_guard", true).put("status", "PASSED"))

            val dismissNonce = UUID.randomUUID().toString()
            val (dismissHost, _) = openFresh(dismissNonce, BotReminderLaunchPolicy.DISPLAY_MS)
            instrumentation.runOnMainSync {
                ensureSafe()
                val card = findCard(dismissHost.window.decorView)
                card.dismissButton.performClick()
                card.dismissButton.performClick()
            }
            awaitGone(dismissNonce)
            SystemClock.sleep(350L)
            check(readProbe(directory, dismissNonce) == null) { "Dismiss unexpectedly opened a task" }
            cases.put(JSONObject().put("case", "dismiss_real_host")
                .put("nonce", dismissNonce).put("probe_deliveries", 0).put("host_finished", true).put("status", "PASSED"))

            val expiryNonce = UUID.randomUUID().toString()
            val (_, expiryCreated) = openFresh(expiryNonce, 2_000L)
            awaitGone(expiryNonce)
            val expiredAfter = captures[expiryNonce]!!.destroyedAt - expiryCreated
            check(expiredAfter >= 1_800L) { "Fresh host finished before its two-second expiry" }
            check(readProbe(directory, expiryNonce) == null) { "Automatic expiry unexpectedly opened a task" }
            cases.put(JSONObject().put("case", "automatic_expiry_real_host")
                .put("nonce", expiryNonce).put("configured_lifetime_ms", 2_000)
                .put("destroyed_after_ms", expiredAfter).put("probe_deliveries", 0).put("status", "PASSED"))

            for (kind in listOf("expired", "future_created", "overlong")) {
                ensureSafe()
                val nonce = UUID.randomUUID().toString()
                val now = SystemClock.elapsedRealtime()
                val created = when (kind) { "expired" -> now - 5_000L; "future_created" -> now + 5_000L; else -> now }
                val expires = when (kind) { "expired" -> now - 1_000L; "future_created" -> created + 2_000L; else -> now + BotReminderLaunchPolicy.DISPLAY_MS + 5_000L }
                context.startActivity(reminderIntent(nonce, created, expires))
                awaitGone(nonce, 5_000L)
                check(readProbe(directory, nonce) == null) { "Rejected $kind intent unexpectedly navigated" }
                cases.put(JSONObject().put("case", "freshness_$kind")
                    .put("nonce", nonce).put("rejected", true).put("probe_deliveries", 0).put("status", "PASSED"))
            }

            report.put("host_cases", cases).put("host_status", "PASSED")
            report.put("tts_engine_check", checkTtsEngine(instrumentation))
            report.put("status", "PASSED")
            File(directory, "report.json").writeText(report.toString(2))
            instrumentation.finish(Activity.RESULT_OK, Bundle().apply { putString("reminder_host", report.toString()) })
        } catch (skip: Skip) {
            report.put("host_cases", cases).put("status", "SKIPPED").put("reason", skip.reason)
            File(directory, "report.json").writeText(report.toString(2))
            instrumentation.finish(Activity.RESULT_OK, Bundle().apply { putString("reminder_host", report.toString()) })
        } catch (error: Throwable) {
            report.put("host_cases", cases).put("status", "FAILED").put("error", error.stackTraceToString())
            File(directory, "report.json").writeText(report.toString(2))
            instrumentation.finish(Activity.RESULT_CANCELED, Bundle().apply { putString("reminder_host", report.toString()) })
        } finally {
            instrumentation.runOnMainSync {
                openedActivities.forEach { if (!it.isFinishing && !it.isDestroyed) it.finish() }
                captures.values.forEach { if (!it.activity.isFinishing && !it.activity.isDestroyed) it.activity.finish() }
                application.unregisterActivityLifecycleCallbacks(lifecycle)
                ownedPendingIntents.forEach { it.cancel() }
            }
        }
    }

    private fun findCard(view: View): StrictBotReminderCardView {
        if (view is StrictBotReminderCardView) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) {
            val found = runCatching { findCard(view.getChildAt(i)) }.getOrNull()
            if (found != null) return found
        }
        error("Actual StrictBotReminderCardView missing from real host")
    }

    private fun readProbe(directory: File, nonce: String): JSONObject? = runCatching {
        val file = File(directory, "probe-$nonce.json")
        if (file.isFile) JSONObject(file.readText()) else null
    }.getOrNull()

    private fun await(reason: String, timeout: Long, condition: () -> Boolean) {
        val expires = SystemClock.elapsedRealtime() + timeout
        while (SystemClock.elapsedRealtime() < expires) {
            if (condition()) return
            SystemClock.sleep(40L)
        }
        check(condition()) { reason }
    }

    /** Actual TTS callbacks, separately isolated from user voice preferences. Never changes ringer/DND/volume. */
    private fun checkTtsEngine(instrumentation: Instrumentation): JSONObject {
        val base = instrumentation.targetContext
        val audio = base.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val keyguard = base.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        val notifications = base.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val result = JSONObject().put("scope", "Actual existing StrictBotPopupSpeech engine callbacks, separate voice fixture")
            .put("audible_output", "Not independently recorded or asserted")
        val safe = !keyguard.isKeyguardLocked && audio.mode == AudioManager.MODE_NORMAL &&
            audio.ringerMode == AudioManager.RINGER_MODE_NORMAL && !audio.isMusicActive &&
            notifications.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALL &&
            !WakeUpPlaybackService.isPlaybackActive()
        if (!safe) return result.put("status", "SKIPPED_EXISTING_AUDIO_SAFETY_POLICY")
        val prefix = "reminder-host-tts-${UUID.randomUUID()}-"
        val preferenceNames = linkedSetOf<String>()
        val context = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                val isolated = prefix + name
                preferenceNames += isolated
                return baseContext.getSharedPreferences(isolated, mode)
            }
        }
        val started = CountDownLatch(1)
        val completed = CountDownLatch(1)
        val statuses = Collections.synchronizedList(mutableListOf<String>())
        var speech: StrictBotPopupSpeech? = null
        try {
            instrumentation.runOnMainSync {
                StrictBotPopupSpeech.setVoiceEnabled(context, true)
                speech = StrictBotPopupSpeech(context,
                    onSpeaking = { if (it) started.countDown() },
                    onStatus = {
                        statuses += it
                        if (it == "Tap Speak to hear again") completed.countDown()
                    })
                speech!!.speak("StrictRoutines reminder voice check.", "host-tts:${UUID.randomUUID()}", manual = true)
            }
            val observedStart = started.await(12L, TimeUnit.SECONDS)
            val observedDone = if (observedStart) completed.await(12L, TimeUnit.SECONDS) else false
            val snapshot = synchronized(statuses) { statuses.toList() }
            return result.put("status", if (observedStart && observedDone) "PASSED_ENGINE_START_AND_DONE" else "NOT_VERIFIED_ENGINE_CALLBACKS")
                .put("on_start", observedStart).put("on_done", observedDone)
                .put("statuses", JSONArray(snapshot)).put("voice_preferences", "fixture-only; original preferences unchanged")
        } finally {
            instrumentation.runOnMainSync {
                speech?.close()
                preferenceNames.forEach { base.deleteSharedPreferences(it) }
            }
        }
    }
}
