package com.strictrecords.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SupabaseSyncArchitectureTest {

    @Test
    fun `supabase url validation requires https and rejects userinfo`() {
        assertTrue(SupabaseConfig.isValidSupabaseUrl("https://tetksbgjodxsvkuudwlz.supabase.co"))
        assertFalse(SupabaseConfig.isValidSupabaseUrl("http://tetksbgjodxsvkuudwlz.supabase.co"))
        assertFalse(SupabaseConfig.isValidSupabaseUrl("http://100.93.80.125:8765"))
        assertFalse(SupabaseConfig.isValidSupabaseUrl("https://user:pass@tetksbgjodxsvkuudwlz.supabase.co"))
    }

    @Test
    fun `evidence storage path is user-scoped and sanitized`() {
        val path = SupabaseStorageClient.buildEvidencePath(
            userId = "11111111-2222-3333-4444-555555555555",
            date = "2026-12-01",
            submissionId = "sub:123/abc",
            fileName = "proof.webp"
        )
        assertEquals("11111111-2222-3333-4444-555555555555/2026-12-01/sub_123_abc.webp", path)
    }

    @Test
    fun `fresh heartbeat without video frames classifies as transport or decoder issue not intentional stop`() {
        val status = IndependentHeartbeatManager.classifyTransportHealth(
            sessionActive = true,
            cameraPermissionGranted = true,
            screenSharingEnabled = true,
            activeCaptureState = "STREAMING",
            videoFramesReceiving = false,
            lastSuccessfulHeartbeatAgeMs = 10_000L
        )
        assertEquals(
            IndependentHeartbeatManager.TransportHealthStatus.TRANSPORT_RECEIVER_OR_DECODER_ISSUE,
            status
        )
    }

    @Test
    fun `explicit screen share stop classifies as intentional termination`() {
        val status = IndependentHeartbeatManager.classifyTransportHealth(
            sessionActive = true,
            cameraPermissionGranted = true,
            screenSharingEnabled = false,
            activeCaptureState = "INTENTIONALLY_STOPPED",
            videoFramesReceiving = false,
            lastSuccessfulHeartbeatAgeMs = 5_000L
        )
        assertEquals(
            IndependentHeartbeatManager.TransportHealthStatus.INTENTIONAL_SCREEN_SHARE_STOP,
            status
        )
    }

    @Test
    fun `missing camera permission is reported independently`() {
        val status = IndependentHeartbeatManager.classifyTransportHealth(
            sessionActive = true,
            cameraPermissionGranted = false,
            screenSharingEnabled = false,
            activeCaptureState = "IDLE",
            videoFramesReceiving = false,
            lastSuccessfulHeartbeatAgeMs = 5_000L
        )
        assertEquals(
            IndependentHeartbeatManager.TransportHealthStatus.CAMERA_PERMISSION_MISSING,
            status
        )
    }
}
