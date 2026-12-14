@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Handles Remind Me Later actions from lock-screen collection notifications
 * and reconciles pending collection tasks after device boot.
 */
class CollectionReminderReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_REMIND_LATER = "com.strictrecords.app.ACTION_COLLECTION_REMIND_LATER"
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action == ACTION_REMIND_LATER) {
            val typeName = intent.getStringExtra(StrictCollectionManager.EXTRA_COLLECTION_TYPE)
            val type = runCatching {
                StrictCollectionManager.CollectionType.valueOf(typeName.orEmpty())
            }.getOrNull() ?: return
            StrictCollectionManager.scheduleRemindMeLater(context.applicationContext, type, 15L)
        } else if (action == Intent.ACTION_BOOT_COMPLETED) {
            StrictCollectionManager.ensureNotificationChannels(context.applicationContext)
            StrictCollectionManager.triggerCollectionCheck(
                context.applicationContext,
                StrictCollectionManager.CollectionType.ACCESSIBILITY_CHECK,
                triggerReason = "Post-boot reconciliation"
            )
        }
    }
}
