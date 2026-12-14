package com.strictrecords.app

import android.app.DownloadManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OnDeviceModelStoreMobileDataTest {

    @Test
    fun `default download config permits both wifi and mobile data`() {
        val cfg = OnDeviceModelStore.computeDownloadNetworkConfig()
        val expectedMask = DownloadManager.Request.NETWORK_WIFI or DownloadManager.Request.NETWORK_MOBILE
        assertEquals(expectedMask, cfg.allowedNetworkTypes)
        assertTrue(cfg.allowedOverMetered)
        assertFalse(cfg.allowedOverRoaming)
    }

    @Test
    fun `explicit wifi only mode excludes mobile data`() {
        val cfg = OnDeviceModelStore.computeDownloadNetworkConfig(
            allowMobileData = false,
            allowMeteredWifi = false
        )
        assertEquals(DownloadManager.Request.NETWORK_WIFI, cfg.allowedNetworkTypes)
        assertFalse(cfg.allowedOverMetered)
        assertFalse(cfg.allowedOverRoaming)
    }
}
