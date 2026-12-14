@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * BroadcastReceiver for Family Mode boundaries, boot/time updates, and notification actions.
 */
class FamilyModeReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "FamilyModeReceiver"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        Log.i(TAG, "onReceive: action=$action")

        val pendingResult = goAsync()
        Thread {
            try {
                when (action) {
                    FamilyModeManager.ACTION_END_FAMILY_MODE -> {
                        FamilyModeManager.endActiveSession(context, "Notification Action: End Family Mode")
                    }
                    FamilyModeManager.ACTION_FAMILY_MODE_BOUNDARY,
                    Intent.ACTION_BOOT_COMPLETED,
                    Intent.ACTION_TIME_CHANGED,
                    Intent.ACTION_TIMEZONE_CHANGED,
                    Intent.ACTION_MY_PACKAGE_REPLACED -> {
                        FamilyModeManager.reconcile(context, "broadcast_$action")
                        FamilyModeManager.syncWithBackend(context)
                    }
                    else -> {
                        FamilyModeManager.reconcile(context, "broadcast_$action")
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error in FamilyModeReceiver processing: ${e.message}", e)
            } finally {
                pendingResult.finish()
            }
        }.start()
    }
}
