@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * BroadcastReceiver triggered by AlarmManager at the 5-minute grace expiry
 * and minute-boundary checks to reconcile restricted-app usage during accessibility interruption.
 */
class AccessibilityGraceAlarmReceiver : BroadcastReceiver() {

    companion object {
        const val ACTION_CHECK_GRACE = "com.strictrecords.app.ACTION_CHECK_ACCESSIBILITY_GRACE"
        const val EXTRA_EPISODE_ID = "episode_id"
    }

    override fun onReceive(context: Context, intent: Intent?) {
        Log.i("StrictRestriction", "AccessibilityGraceAlarmReceiver triggered: action=${intent?.action}")
        val pendingResult = goAsync()
        val appContext = context.applicationContext
        Thread({
            try {
                val status = AccessibilityGraceManager.checkAccessibilityState(appContext)
                if (status.accessState == AccessibilityGraceManager.AccessState.ACCESS_CHECK_FAILED ||
                    status.stateCode == AccessibilityGraceManager.STATE_MONITORING_STATUS_UNKNOWN) {
                    Log.w("StrictRestriction", "Accessibility state unknown/unavailable during alarm; skipping penalty deduction.")
                    return@Thread
                }
                if (!status.isInterrupted) {
                    Log.i("StrictRestriction", "Accessibility and Usage Access are active; skipping grace reconciliation.")
                    return@Thread
                }
                AccessibilityGraceManager.reconcileInterruption(appContext)
            } catch (e: Exception) {
                Log.e("StrictRestriction", "Error in AccessibilityGraceAlarmReceiver: ${e.message}")
            } finally {
                runCatching { pendingResult.finish() }
            }
        }, "StrictGraceAlarmWorker").start()
    }
}
