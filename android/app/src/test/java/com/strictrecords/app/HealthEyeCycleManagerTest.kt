package com.strictrecords.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class HealthEyeCycleManagerTest {

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        HealthEyeCycleManager.resetForTesting(context)
    }

    @Test
    fun midnightCreatesNewCycleWhilePreservingPreviousDayPendingUploads() {
        val dec13Ms = 1797165000000L // 2026-12-13 IST
        val dec14Ms = dec13Ms + 24L * 60L * 60L * 1000L // 2026-12-14 IST

        val day1 = HealthEyeCycleManager.ensureActiveCycle(context, dec13Ms)
        val ev = HealthEyeCycleManager.enqueueCapturedEvidence(
            context,
            HealthEyeCycleManager.QueuedHealthEvidence(
                evidenceId = "he_sleep_dec13",
                collectionDateIso = day1.collectionDateIso,
                childUid = "child_uid_1",
                sourceApp = HealthEyeCycleManager.SourceApp.MI_FITNESS,
                section = "SLEEP",
                capturedAtMs = dec13Ms,
                localFilePath = "/data/user/0/com.strictrecords.app/files/sleep_dec13.png",
                sha256Checksum = "abc123"
            )
        )
        assertEquals(HealthEyeCycleManager.UploadStatus.QUEUED, ev.uploadStatus)

        // Cross midnight into day 2
        val day2 = HealthEyeCycleManager.ensureActiveCycle(context, dec14Ms)
        assertTrue(day2.collectionDateIso != day1.collectionDateIso)
        assertEquals(0, day2.capturedCount(HealthEyeCycleManager.SourceApp.MI_FITNESS))

        // Previous day's pending upload MUST remain intact with its original capture date
        val pending = HealthEyeCycleManager.getPendingUploads(context)
        assertEquals(1, pending.size)
        assertEquals(day1.collectionDateIso, pending.first().collectionDateIso)
        assertEquals("he_sleep_dec13", pending.first().evidenceId)

        // Day 2 counters MUST start at 0 captured, 0 pending
        val day2CountersBefore = HealthEyeCycleManager.getDailyCounters(context, day2.collectionDateIso)
        assertEquals(0, day2CountersBefore.captured)
        assertEquals(0, day2CountersBefore.pendingUploads)

        // Completing Day 1 upload on Day 2 updates Day 1 history, NOT Day 2 counters
        HealthEyeCycleManager.markUploadAcknowledged(context, "he_sleep_dec13", "gs://b/1", "doc_1")
        val day1History = HealthEyeCycleManager.getHealthEvidenceHistory(context, day2.collectionDateIso)
        assertEquals(1, day1History.size)
        assertEquals(1, day1History.first().uploaded)
        assertEquals(0, HealthEyeCycleManager.getDailyCounters(context, day2.collectionDateIso).uploaded)
    }

    @Test
    fun preventsDuplicateEvidenceAndEnforcesReadOnlyGuardrails() {
        val nowMs = System.currentTimeMillis()
        val dateIso = HealthEyeCycleManager.localDateIso(nowMs)
        val item = HealthEyeCycleManager.QueuedHealthEvidence(
            evidenceId = "he_sw_home_1",
            collectionDateIso = dateIso,
            childUid = "child_uid_1",
            sourceApp = HealthEyeCycleManager.SourceApp.SWEATCOIN,
            section = "HOME",
            capturedAtMs = nowMs,
            localFilePath = "/tmp/sw_home.png",
            sha256Checksum = "sha_home_1"
        )
        HealthEyeCycleManager.enqueueCapturedEvidence(context, item)
        HealthEyeCycleManager.enqueueCapturedEvidence(context, item.copy(evidenceId = "he_sw_home_dup"))
        assertEquals(1, HealthEyeCycleManager.getAllQueuedEvidence(context).size)

        // Read-only guardrail checks
        assertTrue(HealthEyeCycleManager.isAllowedReadOnlyNavigationAction("Open Sleep tab"))
        assertTrue(HealthEyeCycleManager.isAllowedReadOnlyNavigationAction("Scroll down"))
        assertFalse(HealthEyeCycleManager.isAllowedReadOnlyNavigationAction("Delete sleep record"))
        assertFalse(HealthEyeCycleManager.isAllowedReadOnlyNavigationAction("Open Settings"))
        assertFalse(HealthEyeCycleManager.isAllowedReadOnlyNavigationAction("Purchase offer"))

        // Mandatory source app allowlist
        assertTrue(HealthEyeCycleManager.isSupportedSourcePackage("com.xiaomi.wearable"))
        assertTrue(HealthEyeCycleManager.isSupportedSourcePackage("in.sweatco.app"))
        assertFalse(HealthEyeCycleManager.isSupportedSourcePackage("com.instagram.android"))
    }
}
