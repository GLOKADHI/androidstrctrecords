package com.strictrecords.app

import android.content.Context
import android.content.res.Configuration
import android.graphics.drawable.BitmapDrawable
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageView
import android.widget.ScrollView
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DevicesPairingDashboardTest {

    private lateinit var context: Context

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        EverydayTropicalTheme.setMode(context, EverydayTropicalTheme.ThemeMode.DARK_TROPICAL_MONSOON)
    }

    // ── 1. No Windows device paired ──────────────────────────────────────────

    @Test
    fun noWindowsDevicePaired_showsInvitingEmptyStateAndHidesDeviceManagement() {
        val overview = DevicesPairingState.buildWindowsOverviewState(
            isRegistered = false,
            registration = null,
            rawPairingStatus = "NOT_REGISTERED",
            isNetworkAvailable = true,
            pendingSyncCount = 0,
            lastSyncLabel = "Never",
            lastSyncError = null
        )
        assertFalse(overview.isPaired)
        assertEquals(DevicesPairingState.WindowsConnectionStatus.PAIRING_REQUIRED, overview.connectionStatus)
        assertEquals("Connect your Windows PC", overview.emptyTitle)

        val snap = sampleSnapshot(overview = overview)
        val root = DevicesPairingUi.createView(
            context,
            snap,
            DevicesPairingUi.Callbacks(enableLiveTickers = false)
        )

        val texts = collectTexts(root)
        assertTrue(texts.any { it == "Devices" })
        assertTrue(texts.any { it == "Manage your connected devices" })
        assertTrue(texts.any { it == "Connect your Windows PC" })
        assertTrue(texts.any { it.contains("Pair your PC to synchronize StrictRecords activity") })
        assertNull(root.findViewWithTag<View>("devices_section_management"))
        assertEquals(1, snap.connectedDevices.size) // Only real current Android device
        assertTrue(snap.connectedDevices.first().isCurrentDevice)
    }

    // ── 2. QR generation succeeds ────────────────────────────────────────────

    @Test
    fun qrGenerationSucceeds_rendersRealZxingBitmapCountdownAndRejectsCredentials() {
        val now = 1_700_000_000_000L
        val validSession = DevicesPairingState.QrPairingSession(
            qrPayload = "strictrecords://pair?session=SR-AB12-CD34&v=2",
            createdAtMs = now,
            expiresAtMs = now + 180_000L
        )
        assertTrue(validSession.isValidToken())
        assertFalse(validSession.isExpired(now))
        assertEquals(180, validSession.remainingSeconds(now))

        // Must never generate QR from empty or credential-bearing payloads
        val unsafeSession = DevicesPairingState.QrPairingSession(
            qrPayload = "strictrecords://pair?device_token=secret123",
            createdAtMs = now,
            expiresAtMs = now + 180_000L
        )
        assertFalse(unsafeSession.isValidToken())
        assertNull(DevicesPairingComponents.renderRealQrBitmap(unsafeSession, 240))

        val bmp = DevicesPairingComponents.renderRealQrBitmap(validSession, 240)
        assertNotNull(bmp)
        assertEquals(240, bmp!!.width)

        val root = DevicesPairingUi.createView(
            context,
            sampleSnapshot(qrSession = validSession, supportsQrGeneration = true),
            DevicesPairingUi.Callbacks(
                nowMsProvider = { now },
                enableLiveTickers = false
            )
        )
        val qrImage = root.findViewWithTag<ImageView>("devices_generated_qr_image")
        assertNotNull(qrImage)
        assertTrue(qrImage!!.drawable is BitmapDrawable)
        val countdown = root.findViewWithTag<TextView>("devices_qr_countdown")
        assertNotNull(countdown)
        assertTrue(countdown!!.text.toString().contains("3:00"))
    }

    // ── 3. QR expires ────────────────────────────────────────────────────────

    @Test
    fun qrExpires_displaysExpiredNoticeAndRegenerateAction() {
        val created = 1_700_000_000_000L
        val expiredNow = created + 200_000L
        val expiredSession = DevicesPairingState.QrPairingSession(
            qrPayload = "strictrecords://pair?session=SR-9988-7766",
            createdAtMs = created,
            expiresAtMs = created + 120_000L
        )
        assertTrue(expiredSession.isExpired(expiredNow))
        assertEquals(0, expiredSession.remainingSeconds(expiredNow))

        val root = DevicesPairingUi.createView(
            context,
            sampleSnapshot(qrSession = expiredSession, supportsQrGeneration = true),
            DevicesPairingUi.Callbacks(
                nowMsProvider = { expiredNow },
                onGenerateQrCode = { _ -> },
                enableLiveTickers = false
            )
        )
        assertNull(root.findViewWithTag<ImageView>("devices_generated_qr_image"))
        val expiredNotice = root.findViewWithTag<TextView>("devices_qr_expired_notice")
        assertNotNull(expiredNotice)
        assertTrue(expiredNotice!!.text.toString().contains("expired", ignoreCase = true))

        val regenBtn = root.findViewWithTag<TextView>("devices_generate_qr_btn")
        assertNotNull(regenBtn)
        assertEquals("Regenerate QR Code", regenBtn!!.text.toString())
    }

    // ── 4. QR regeneration ───────────────────────────────────────────────────

    @Test
    fun qrRegeneration_invokesCallbackAndRendersFreshQrBitmap() {
        val now = 1_700_000_500_000L
        val expiredSession = DevicesPairingState.QrPairingSession(
            qrPayload = "strictrecords://pair?session=SR-OLD1-OLD2",
            createdAtMs = now - 300_000L,
            expiresAtMs = now - 60_000L
        )
        var regenerateCalls = 0
        val root = DevicesPairingUi.createView(
            context,
            sampleSnapshot(qrSession = expiredSession, supportsQrGeneration = true),
            DevicesPairingUi.Callbacks(
                nowMsProvider = { now },
                enableLiveTickers = false,
                onGenerateQrCode = { deliver ->
                    regenerateCalls++
                    deliver(
                        DevicesPairingState.QrPairingSession(
                            qrPayload = "strictrecords://pair?session=SR-NEW1-NEW2",
                            createdAtMs = now,
                            expiresAtMs = now + 180_000L
                        )
                    )
                }
            )
        )

        val regenBtn = root.findViewWithTag<View>("devices_generate_qr_btn")
        assertNotNull(regenBtn)
        regenBtn!!.performClick()
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        assertEquals(1, regenerateCalls)
        assertNotNull(root.findViewWithTag<ImageView>("devices_generated_qr_image"))
        val countdown = root.findViewWithTag<TextView>("devices_qr_countdown")
        assertNotNull(countdown)
        assertTrue(countdown!!.text.toString().contains("3:00"))
    }

    // ── 5. Manual code entered correctly ─────────────────────────────────────

    @Test
    fun manualCodeEnteredCorrectly_normalizesFormatsAndSubmitsPairing() {
        val pin = DevicesPairingState.validateManualPairingCode(" 482910 ")
        assertTrue(pin.isValid)
        assertEquals("482910", pin.normalizedCode)

        val srCode = DevicesPairingState.validateManualPairingCode("sr-ab12-cd34")
        assertTrue(srCode.isValid)
        assertEquals("SR-AB12-CD34", srCode.normalizedCode)

        val compactAlpha = DevicesPairingState.validateManualPairingCode("ab12cd34")
        assertTrue(compactAlpha.isValid)
        assertEquals("SR-AB12-CD34", compactAlpha.normalizedCode)

        var submittedCode: String? = null
        val root = DevicesPairingUi.createView(
            context,
            sampleSnapshot(),
            DevicesPairingUi.Callbacks(
                enableLiveTickers = false,
                onSubmitManualPairing = { code, _, _ -> submittedCode = code }
            )
        )

        val input = root.findViewWithTag<EditText>("devices_manual_code_input")
        val pairBtn = root.findViewWithTag<View>("devices_manual_pair_btn")
        assertNotNull(input)
        assertNotNull(pairBtn)

        input!!.setText("sr-ab12-cd34")
        pairBtn!!.performClick()

        assertEquals("SR-AB12-CD34", submittedCode)
        assertNotNull(root.findViewWithTag<View>("devices_section_pairing_progress"))
    }

    // ── 6. Invalid pairing code ──────────────────────────────────────────────

    @Test
    fun invalidPairingCode_showsHelpfulValidationErrorAndBlocksSubmission() {
        val emptyRes = DevicesPairingState.validateManualPairingCode("   ")
        assertFalse(emptyRes.isValid)
        assertNotNull(emptyRes.errorMessage)

        val shortRes = DevicesPairingState.validateManualPairingCode("123")
        assertFalse(shortRes.isValid)
        assertTrue(shortRes.errorMessage!!.contains("Invalid format"))

        val symbolsRes = DevicesPairingState.validateManualPairingCode("SR-@#$!-1234")
        assertFalse(symbolsRes.isValid)
        assertTrue(symbolsRes.errorMessage!!.contains("letters, numbers, and hyphens"))

        var called = false
        val root = DevicesPairingUi.createView(
            context,
            sampleSnapshot(),
            DevicesPairingUi.Callbacks(
                enableLiveTickers = false,
                onSubmitManualPairing = { _, _, _ -> called = true }
            )
        )
        root.findViewWithTag<EditText>("devices_manual_code_input")!!.setText("123")
        root.findViewWithTag<View>("devices_manual_pair_btn")!!.performClick()

        assertFalse(called)
        val feedback = root.findViewWithTag<TextView>("devices_manual_validation_feedback")
        assertNotNull(feedback)
        assertEquals(View.VISIBLE, feedback!!.visibility)
        assertTrue(feedback.text.toString().contains("Invalid format"))
    }

    // ── 7. Windows device unavailable ────────────────────────────────────────

    @Test
    fun windowsDeviceUnavailable_reportsConnectionLostAndSanitizedMessage() {
        val sanitized = DevicesPairingState.sanitizePairingError("ConnectException: Connection refused to 192.168.1.42:8787")
        assertTrue(sanitized.contains("currently unreachable", ignoreCase = true))
        assertFalse(sanitized.contains("ConnectException"))

        val overview = DevicesPairingState.buildWindowsOverviewState(
            isRegistered = true,
            registration = sampleRegistrationJson(),
            rawPairingStatus = "OFFLINE",
            isNetworkAvailable = true,
            pendingSyncCount = 0,
            lastSyncLabel = "10:15 AM",
            lastSyncError = "Connection refused"
        )
        assertEquals(DevicesPairingState.WindowsConnectionStatus.CONNECTION_LOST, overview.connectionStatus)
    }

    // ── 8. Pairing request times out ─────────────────────────────────────────

    @Test
    fun pairingRequestTimesOut_transitionsToFailedWithRetryAndTroubleshooting() {
        val timeoutErr = DevicesPairingState.sanitizePairingError("SocketTimeoutException: timed out waiting for host")
        assertTrue(timeoutErr.contains("timed out", ignoreCase = true))
        assertFalse(timeoutErr.contains("SocketTimeoutException"))

        val root = DevicesPairingUi.createView(
            context,
            sampleSnapshot(),
            DevicesPairingUi.Callbacks(
                enableLiveTickers = false,
                onSubmitManualPairing = { _, _, onComplete ->
                    onComplete(false, "Request timed out while contacting Windows PC")
                }
            )
        )
        root.findViewWithTag<EditText>("devices_manual_code_input")!!.setText("482910")
        root.findViewWithTag<View>("devices_manual_pair_btn")!!.performClick()
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        val statusSection = root.findViewWithTag<View>("devices_section_pairing_status")
        assertNotNull(statusSection)
        val texts = collectTexts(statusSection!!)
        assertTrue(texts.any { it.contains("PAIRING FAILED") })
        assertTrue(texts.any { it.contains("timed out", ignoreCase = true) })
        assertNotNull(root.findViewWithTag<View>("devices_status_retry_btn"))
        assertNotNull(root.findViewWithTag<View>("devices_status_troubleshooting_link"))
    }

    // ── 9. Pairing succeeds ──────────────────────────────────────────────────

    @Test
    fun pairingSucceeds_advancesThroughAllFiveStagesAndShowsPairedStatus() {
        var refreshCalled = false
        val root = DevicesPairingUi.createView(
            context,
            sampleSnapshot(),
            DevicesPairingUi.Callbacks(
                enableLiveTickers = false,
                onRequestRefresh = { refreshCalled = true },
                onSubmitManualPairing = { _, onStage, onComplete ->
                    onStage(DevicesPairingState.PairingStage.REQUEST_CREATED)
                    onStage(DevicesPairingState.PairingStage.DEVICE_DETECTED)
                    onStage(DevicesPairingState.PairingStage.SECURE_AUTH)
                    onStage(DevicesPairingState.PairingStage.DEVICE_REGISTERED)
                    onStage(DevicesPairingState.PairingStage.INITIAL_SYNC)
                    onComplete(true, "Paired with DESKTOP-WORKSTATION.")
                }
            )
        )
        root.findViewWithTag<EditText>("devices_manual_code_input")!!.setText("482910")
        root.findViewWithTag<View>("devices_manual_pair_btn")!!.performClick()
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        assertTrue(refreshCalled)
        for (stage in DevicesPairingState.PairingStage.entries) {
            assertNotNull(
                "Missing stage view for ${stage.name}",
                root.findViewWithTag<View>("devices_stage_${stage.name.lowercase()}")
            )
        }
        assertNotNull(root.findViewWithTag<View>("devices_status_open_details_btn"))
    }

    // ── 10. Initial synchronization succeeds ─────────────────────────────────

    @Test
    fun initialSynchronizationSucceeds_reportsHealthyAndUpToDate() {
        val overview = DevicesPairingState.buildWindowsOverviewState(
            isRegistered = true,
            registration = sampleRegistrationJson(),
            rawPairingStatus = "ONLINE",
            isNetworkAvailable = true,
            pendingSyncCount = 0,
            lastSyncLabel = "2:40 PM",
            lastSyncError = null
        )
        val health = DevicesPairingState.buildConnectionHealthState(
            overview = overview,
            isNetworkAvailable = true,
            cloudSyncEnabled = true,
            cloudSignedIn = true,
            backendReachable = true,
            pendingSyncCount = 0,
            lastSyncLabel = "2:40 PM",
            lastSyncError = null,
            lastHeartbeatMs = 1_700_000_000_000L,
            strictSessionActive = false,
            strictSessionId = "",
            hasUsageAccess = true,
            phoneLockStatus = "Unlocked",
            bluetoothAutoStatus = "Connected"
        )
        assertEquals("HEALTHY", health.summaryBadge)
        assertEquals("Up to date", health.syncStatus.value)
        assertEquals(DevicesPairingState.StatusTone.SUCCESS, health.syncStatus.tone)
        assertEquals("Connected", health.backendStatus.value)
        assertEquals("Connected", health.localNetworkStatus.value)
    }

    // ── 11. Windows device disconnects ───────────────────────────────────────

    @Test
    fun windowsDeviceDisconnects_updatesOverviewAndHealthToDisconnected() {
        val overview = DevicesPairingState.buildWindowsOverviewState(
            isRegistered = true,
            registration = sampleRegistrationJson(),
            rawPairingStatus = "OFFLINE",
            isNetworkAvailable = true,
            pendingSyncCount = 0,
            lastSyncLabel = "1:05 PM",
            lastSyncError = null
        )
        assertTrue(overview.isPaired)
        assertEquals(DevicesPairingState.WindowsConnectionStatus.CONNECTION_LOST, overview.connectionStatus)

        val health = sampleHealth(overview = overview, backendReachable = false)
        assertEquals("DISCONNECTED", health.summaryBadge)
        assertTrue(health.windowsStatus.value.contains("Connection lost"))
    }

    // ── 12. Windows device reconnects ────────────────────────────────────────

    @Test
    fun windowsDeviceReconnects_restoresConnectedStatusAndManagementActions() {
        val overview = DevicesPairingState.buildWindowsOverviewState(
            isRegistered = true,
            registration = sampleRegistrationJson(),
            rawPairingStatus = "ONLINE",
            isNetworkAvailable = true,
            pendingSyncCount = 0,
            lastSyncLabel = "2:55 PM",
            lastSyncError = null
        )
        assertTrue(overview.isPaired)
        assertEquals(DevicesPairingState.WindowsConnectionStatus.CONNECTED, overview.connectionStatus)

        val root = DevicesPairingUi.createView(
            context,
            sampleSnapshot(overview = overview, health = sampleHealth(overview = overview, backendReachable = true)),
            DevicesPairingUi.Callbacks(enableLiveTickers = false)
        )
        val badge = root.findViewWithTag<TextView>("devices_overview_status_badge")
        assertNotNull(badge)
        assertEquals("Connected", badge!!.text.toString())
        assertNotNull(root.findViewWithTag<View>("devices_section_management"))
        assertNotNull(root.findViewWithTag<View>("devices_mgmt_sync_btn"))
        assertNotNull(root.findViewWithTag<View>("devices_mgmt_unpair_btn"))
    }

    // ── 13. Backend unavailable ──────────────────────────────────────────────

    @Test
    fun backendUnavailable_distinguishesBackendStatusFromLocalNetwork() {
        val overview = DevicesPairingState.buildWindowsOverviewState(
            isRegistered = true,
            registration = sampleRegistrationJson(),
            rawPairingStatus = "REGISTERED",
            isNetworkAvailable = true,
            pendingSyncCount = 2,
            lastSyncLabel = "11:00 AM",
            lastSyncError = "503 Service Unavailable"
        )
        val health = DevicesPairingState.buildConnectionHealthState(
            overview = overview,
            isNetworkAvailable = true,
            cloudSyncEnabled = true,
            cloudSignedIn = true,
            backendReachable = false,
            pendingSyncCount = 2,
            lastSyncLabel = "11:00 AM",
            lastSyncError = "503 Service Unavailable",
            lastHeartbeatMs = 0L,
            strictSessionActive = false,
            strictSessionId = "",
            hasUsageAccess = true,
            phoneLockStatus = "Unlocked",
            bluetoothAutoStatus = "Off"
        )
        assertEquals("Unreachable", health.backendStatus.value)
        assertEquals(DevicesPairingState.StatusTone.ERROR, health.backendStatus.tone)
        assertEquals("Connected", health.localNetworkStatus.value)
        assertEquals(DevicesPairingState.StatusTone.SUCCESS, health.localNetworkStatus.tone)
        assertTrue(health.syncStatus.value.contains("Pending (2 queued)"))
    }

    // ── 14. Multiple connected devices ───────────────────────────────────────

    @Test
    fun multipleConnectedDevices_rendersDeduplicatedRealDevicesWithoutFakes() {
        val overview = DevicesPairingState.buildWindowsOverviewState(
            isRegistered = true,
            registration = sampleRegistrationJson(pcName = "DESKTOP-STUDIO"),
            rawPairingStatus = "ONLINE",
            isNetworkAvailable = true,
            pendingSyncCount = 0,
            lastSyncLabel = "3:00 PM",
            lastSyncError = null
        )
        val extraLaptop = DevicesPairingState.ConnectedDeviceRow(
            deviceId = "win-laptop-99887766",
            shortenedId = "win-lapt…7766",
            name = "LAPTOP-TRAVEL",
            platform = DevicesPairingState.DevicePlatform.WINDOWS,
            platformLabel = "Windows PC",
            statusLabel = "Offline",
            statusTone = DevicesPairingState.StatusTone.NEUTRAL,
            lastSeenLabel = "Yesterday",
            isCurrentDevice = false
        )
        val duplicateDesktop = extraLaptop.copy(name = "DESKTOP-STUDIO")

        val devices = DevicesPairingState.buildConnectedDevicesList(
            currentAndroidName = "Pixel 8 Pro",
            currentAndroidId = "android-dev-1234567890",
            overview = overview,
            extraPairedRecords = listOf(extraLaptop, duplicateDesktop)
        )
        assertEquals(3, devices.size)
        assertEquals("Pixel 8 Pro", devices[0].name)
        assertEquals("DESKTOP-STUDIO", devices[1].name)
        assertEquals("LAPTOP-TRAVEL", devices[2].name)

        val root = DevicesPairingUi.createView(
            context,
            sampleSnapshot(overview = overview, connectedDevices = devices),
            DevicesPairingUi.Callbacks(enableLiveTickers = false)
        )
        assertNotNull(root.findViewWithTag<View>("devices_connected_row_0"))
        assertNotNull(root.findViewWithTag<View>("devices_connected_row_1"))
        assertNotNull(root.findViewWithTag<View>("devices_connected_row_2"))
        assertNull(root.findViewWithTag<View>("devices_connected_row_3"))
    }

    // ── 15. Dark mode & section hierarchy / no nested ScrollViews ────────────

    @Test
    fun darkMode_rendersAllEightOrderedSectionsAndNoNestedScrollViews() {
        EverydayTropicalTheme.setMode(context, EverydayTropicalTheme.ThemeMode.DARK_TROPICAL_MONSOON)
        val pal = EverydayTropicalTheme.palette(context)
        assertFalse(pal.isLight)

        val overview = DevicesPairingState.buildWindowsOverviewState(
            isRegistered = true,
            registration = sampleRegistrationJson(),
            rawPairingStatus = "ONLINE",
            isNetworkAvailable = true,
            pendingSyncCount = 0,
            lastSyncLabel = "3:15 PM",
            lastSyncError = null
        )
        val progress = DevicesPairingState.PairingProgressState(
            phase = DevicesPairingState.PairingPhase.PAIRING,
            completedStages = setOf(DevicesPairingState.PairingStage.REQUEST_CREATED),
            activeStage = DevicesPairingState.PairingStage.DEVICE_DETECTED,
            startedAtMs = 1_700_000_000_000L,
            failureReason = null,
            canRetry = false,
            canCancel = true
        )
        val root = DevicesPairingUi.createView(
            context,
            sampleSnapshot(overview = overview, progress = progress),
            DevicesPairingUi.Callbacks(enableLiveTickers = false)
        )

        val expectedTags = listOf(
            "devices_section_header",
            "devices_section_overview",
            "devices_section_pair_header",
            "devices_option_qr_card",
            "devices_option_manual_card",
            "devices_section_pairing_progress",
            "devices_section_pairing_status",
            "devices_section_connection_health",
            "devices_section_connected_list",
            "devices_section_management"
        )
        expectedTags.forEach { tag ->
            assertNotNull("Expected section $tag", root.findViewWithTag<View>(tag))
        }
        assertEquals(0, countScrollViews(root))

        // Verify token is never leaked into any rendered TextView
        val texts = collectTexts(root)
        assertFalse(texts.any { it.contains("secret_device_token_xyz") })
    }

    // ── 16. Light mode ───────────────────────────────────────────────────────

    @Test
    fun lightMode_usesSummerDayPaletteAndInflatesCleanly() {
        EverydayTropicalTheme.setMode(context, EverydayTropicalTheme.ThemeMode.LIGHT_SUMMER_DAY)
        val pal = EverydayTropicalTheme.palette(context)
        assertTrue(pal.isLight)
        assertEquals("#F5EFE3", pal.bg)

        val root = DevicesPairingUi.createView(
            context,
            sampleSnapshot(),
            DevicesPairingUi.Callbacks(enableLiveTickers = false)
        )
        assertNotNull(root.findViewWithTag<View>("devices_section_header"))
        assertNotNull(root.findViewWithTag<View>("devices_option_qr_card"))
        assertNotNull(root.findViewWithTag<View>("devices_option_manual_card"))
        assertNotNull(root.findViewWithTag<View>("devices_section_connection_health"))
    }

    // ── 17. Small screen (320dp) and keyboard layout ─────────────────────────

    @Test
    fun smallScreen320dpAndKeyboard_measuresCleanlyWithImeDoneAction() {
        val compactConfig = Configuration(context.resources.configuration).apply {
            screenWidthDp = 320
            screenHeightDp = 568
        }
        val compactContext = context.createConfigurationContext(compactConfig)

        val overview = DevicesPairingState.buildWindowsOverviewState(
            isRegistered = true,
            registration = sampleRegistrationJson(pcName = "DESKTOP-VERY-LONG-WORKSTATION-NAME"),
            rawPairingStatus = "ONLINE",
            isNetworkAvailable = true,
            pendingSyncCount = 0,
            lastSyncLabel = "4:00 PM",
            lastSyncError = null
        )
        val root = DevicesPairingUi.createView(
            compactContext,
            sampleSnapshot(overview = overview),
            DevicesPairingUi.Callbacks(enableLiveTickers = false)
        )

        val widthSpec = View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        root.measure(widthSpec, heightSpec)
        root.layout(0, 0, root.measuredWidth, root.measuredHeight)

        assertEquals(320, root.measuredWidth)
        assertTrue(root.measuredHeight > 0)

        val input = root.findViewWithTag<EditText>("devices_manual_code_input")
        assertNotNull(input)
        assertEquals(EditorInfo.IME_ACTION_DONE, input!!.imeOptions)
        assertEquals(1, input.maxLines)
    }

    @Test
    fun eachSection_hasDistinctBackgroundInLightAndDarkModes() {
        val sections = listOf(
            EverydayTropicalTheme.TropicalScene.HOME_DASHBOARD,
            EverydayTropicalTheme.TropicalScene.TASKS_SCHEDULE,
            EverydayTropicalTheme.TropicalScene.DIET_HEALTH,
            EverydayTropicalTheme.TropicalScene.MARKETPLACE,
            EverydayTropicalTheme.TropicalScene.DEVICES,
            EverydayTropicalTheme.TropicalScene.SETTINGS,
            EverydayTropicalTheme.TropicalScene.GYM_ACTIVITY,
            EverydayTropicalTheme.TropicalScene.FAMILY_MODE,
            EverydayTropicalTheme.TropicalScene.EVIDENCE_HISTORY,
            EverydayTropicalTheme.TropicalScene.STRICT_SESSION
        )
        val lightDrawables = sections.map { EverydayTropicalTheme.backdropFor(it, light = true).drawableResId }
        val darkDrawables = sections.map { EverydayTropicalTheme.backdropFor(it, light = false).drawableResId }

        assertEquals(sections.size, lightDrawables.toSet().size)
        assertEquals(sections.size, darkDrawables.toSet().size)
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private fun sampleRegistrationJson(pcName: String = "DESKTOP-MAIN"): JSONObject =
        JSONObject().apply {
            put("device_id", "android-strictrecords-device-99887766")
            put("device_name", "Pixel 8")
            put("paired_pc_name", pcName)
            put("server_endpoint", "http://192.168.1.42:8787")
            put("device_token", "secret_device_token_xyz")
            put("registered_at", "2026-04-05T10:30:00Z")
        }

    private fun sampleHealth(
        overview: DevicesPairingState.WindowsOverviewState,
        backendReachable: Boolean = false
    ): DevicesPairingState.ConnectionHealthState =
        DevicesPairingState.buildConnectionHealthState(
            overview = overview,
            isNetworkAvailable = true,
            cloudSyncEnabled = false,
            cloudSignedIn = false,
            backendReachable = backendReachable,
            pendingSyncCount = 0,
            lastSyncLabel = overview.lastSyncLabel,
            lastSyncError = null,
            lastHeartbeatMs = 0L,
            strictSessionActive = false,
            strictSessionId = "",
            hasUsageAccess = true,
            phoneLockStatus = "Unlocked",
            bluetoothAutoStatus = "Off"
        )

    private fun sampleSnapshot(
        overview: DevicesPairingState.WindowsOverviewState = DevicesPairingState.buildWindowsOverviewState(
            isRegistered = false,
            registration = null,
            rawPairingStatus = "NOT_REGISTERED",
            isNetworkAvailable = true,
            pendingSyncCount = 0,
            lastSyncLabel = "Never",
            lastSyncError = null
        ),
        progress: DevicesPairingState.PairingProgressState = DevicesPairingState.PairingProgressState(
            phase = if (overview.isPaired) DevicesPairingState.PairingPhase.PAIRED else DevicesPairingState.PairingPhase.UNPAIRED,
            completedStages = if (overview.isPaired) DevicesPairingState.PairingStage.entries.toSet() else emptySet(),
            activeStage = null,
            startedAtMs = 0L,
            failureReason = null,
            canRetry = false,
            canCancel = false
        ),
        qrSession: DevicesPairingState.QrPairingSession? = null,
        health: DevicesPairingState.ConnectionHealthState = sampleHealth(overview),
        connectedDevices: List<DevicesPairingState.ConnectedDeviceRow> = DevicesPairingState.buildConnectedDevicesList(
            currentAndroidName = "Pixel 8",
            currentAndroidId = "android-dev-12345678",
            overview = overview
        ),
        supportsQrGeneration: Boolean = false
    ): DevicesPairingUi.Snapshot = DevicesPairingUi.Snapshot(
        overview = overview,
        pairingProgress = progress,
        qrSession = qrSession,
        connectionHealth = health,
        connectedDevices = connectedDevices,
        serverEndpoint = if (overview.isPaired) "http://192.168.1.42:8787" else "",
        supportsQrGeneration = supportsQrGeneration
    )

    private fun collectTexts(view: View): List<String> {
        val out = mutableListOf<String>()
        if (view is TextView) {
            view.text?.toString()?.takeIf { it.isNotBlank() }?.let { out.add(it) }
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                out.addAll(collectTexts(view.getChildAt(i)))
            }
        }
        return out
    }

    private fun countScrollViews(view: View): Int {
        var count = if (view is ScrollView) 1 else 0
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                count += countScrollViews(view.getChildAt(i))
            }
        }
        return count
    }
}
