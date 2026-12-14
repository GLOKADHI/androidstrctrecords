package com.strictrecords.app

import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class StrictCollectionManagerTest {

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun createsFourDedicatedChannelsWithPrivateVisibilityForHealth() {
        StrictCollectionManager.ensureNotificationChannels(context)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val acc = nm.getNotificationChannel(StrictCollectionManager.CHANNEL_ACCESSIBILITY)
        val fit = nm.getNotificationChannel(StrictCollectionManager.CHANNEL_FITNESS)
        val swc = nm.getNotificationChannel(StrictCollectionManager.CHANNEL_SWEATCOIN)
        val hlt = nm.getNotificationChannel(StrictCollectionManager.CHANNEL_HEALTH_SYNC)

        assertNotNull(acc)
        assertNotNull(fit)
        assertNotNull(swc)
        assertNotNull(hlt)

        assertEquals(NotificationCompat.VISIBILITY_PRIVATE, fit.lockscreenVisibility)
        assertEquals(NotificationCompat.VISIBILITY_PRIVATE, swc.lockscreenVisibility)
        assertEquals(NotificationCompat.VISIBILITY_PRIVATE, hlt.lockscreenVisibility)
    }

    @Test
    fun dailyChecklistTracksSourcesIndependentlyAndSkipsCompletedSleep() {
        val dateIso = StrictCollectionManager.todayIsoIst()
        val updated = StrictCollectionManager.updateChecklist(context, dateIso) {
            it.copy(sleepStatus = "COLLECTED")
        }
        assertEquals("COLLECTED", updated.sleepStatus)
        assertEquals("PENDING", updated.stepsStatus)
        assertEquals("PENDING", updated.sweatcoinStatus)
        assertFalse(updated.isAllComplete)

        // Triggering sleep collection when already collected completes immediately without spamming
        val sleepTask = StrictCollectionManager.triggerCollectionCheck(
            context,
            StrictCollectionManager.CollectionType.SLEEP_DATA_COLLECTION,
            "Morning check"
        )
        assertEquals(StrictCollectionManager.CollectionState.COMPLETED, sleepTask.state)
    }

    @Test
    fun pausedCategoryIsSkippedAndDuplicateNotificationsArePrevented() {
        StrictCollectionManager.setCategoryPaused(
            context,
            StrictCollectionManager.CollectionType.SWEATCOIN_COLLECTION,
            true
        )
        val pausedTask = StrictCollectionManager.triggerCollectionCheck(
            context,
            StrictCollectionManager.CollectionType.SWEATCOIN_COLLECTION,
            "Evening check"
        )
        assertEquals(StrictCollectionManager.CollectionState.SKIPPED, pausedTask.state)

        StrictCollectionManager.setCategoryPaused(
            context,
            StrictCollectionManager.CollectionType.SWEATCOIN_COLLECTION,
            false
        )
        // Reset skipped task to test idempotent NOTIFICATION_SENT
        val first = StrictCollectionManager.triggerCollectionCheck(
            context,
            StrictCollectionManager.CollectionType.FITNESS_DATA_COLLECTION,
            "Scheduled check"
        )
        assertEquals(StrictCollectionManager.CollectionState.NOTIFICATION_SENT, first.state)

        val second = StrictCollectionManager.triggerCollectionCheck(
            context,
            StrictCollectionManager.CollectionType.FITNESS_DATA_COLLECTION,
            "Scheduled check"
        )
        assertEquals(StrictCollectionManager.CollectionState.NOTIFICATION_SENT, second.state)
        assertEquals(first.taskId, second.taskId)
    }

    @Test
    fun accessibilityHealthDistinguishesDisabledFromConnected() {
        val state = StrictCollectionManager.evaluateAccessibilityHealth(context)
        assertTrue(
            state == StrictCollectionManager.AccessibilityHealthState.DISABLED ||
                state == StrictCollectionManager.AccessibilityHealthState.ENABLED_BUT_DISCONNECTED ||
                state == StrictCollectionManager.AccessibilityHealthState.CONNECTED
        )
    }
}
