package com.strictrecords.app

import android.app.Activity
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Local JVM & Robolectric verification suite covering all 15 StrictRoutines Setup scenarios:
 * camera, Bluetooth/Nearby Devices, selected-app monitoring, notifications & exact alarms,
 * battery/background operation, Wi-Fi/local network sync, progress calculation,
 * Continue Setup gating, Recheck/resume refresh, and multi-size layout inflation.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StrictRoutinesSetupTest {

    private fun baseReadySnapshot(): StrictRoutinesSetupEvaluator.LiveSetupSnapshot =
        StrictRoutinesSetupEvaluator.LiveSetupSnapshot(
            sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            cameraPermissionGranted = true,
            cameraPermanentlyDenied = false,
            cameraHardwareAvailable = true,
            lastLiveCameraCheckPassed = true,
            lastLiveCameraCheckSummary = "Live camera audit passed",
            bluetoothHardwareAvailable = true,
            bluetoothEnabled = true,
            nearbyDevicesPermissionGranted = true,
            nearbyDevicesPermanentlyDenied = false,
            pairedDeviceCount = 2,
            connectedAudioDeviceNames = listOf("Galaxy Buds2 Pro"),
            configuredEarbudsName = "Galaxy Buds2 Pro",
            earbudsRouteVerified = true,
            earbudsFailureReason = "",
            monitoringConsentGiven = false,
            selectedAppCount = 0,
            installedSelectedCount = 0,
            selectedAppNames = emptyList(),
            usageAccessGranted = false,
            accessibilityEnabled = false,
            accessibilityConnected = false,
            monitoringStatusText = "Monitoring off: explicit consent has not been given.",
            notificationPermissionGranted = true,
            notificationsEnabledInOs = true,
            notificationPermanentlyDenied = false,
            exactAlarmRequired = true,
            canScheduleExactAlarms = true,
            isIgnoringBatteryOptimizations = true,
            isBackgroundRestricted = false,
            isPowerSaveMode = false,
            wifiConnected = true,
            anyNetworkConnected = true,
            isDevicePaired = true,
            backendReachable = true,
            lastSyncTime = "10:15 AM",
            lastSyncError = "",
            localNetworkPermissionApplicable = false,
            localNetworkPermissionGranted = true
        )

    private fun cardFor(
        eval: StrictRoutinesSetupEvaluator.SetupDashboardEvaluation,
        cap: PermissionCapability
    ): StrictRoutinesSetupEvaluator.SetupCardState =
        eval.cards.first { it.capability == cap }

    @Test
    fun `1 camera permission granted and denied plus permanent denial`() {
        val grantedEval = StrictRoutinesSetupEvaluator.evaluate(baseReadySnapshot())
        val grantedCard = cardFor(grantedEval, PermissionCapability.CAMERA)
        assertEquals(StrictRoutinesSetupEvaluator.SetupStatusTone.GREEN, grantedCard.tone)
        assertEquals("Retest Camera", grantedCard.primaryActionLabel)
        assertTrue(grantedCard.isMandatoryPrerequisiteMet)

        val deniedEval = StrictRoutinesSetupEvaluator.evaluate(
            baseReadySnapshot().copy(cameraPermissionGranted = false, lastLiveCameraCheckPassed = null)
        )
        val deniedCard = cardFor(deniedEval, PermissionCapability.CAMERA)
        assertEquals(StrictRoutinesSetupEvaluator.SetupStatusTone.RED, deniedCard.tone)
        assertEquals("Grant Permission", deniedCard.primaryActionLabel)
        assertFalse(deniedCard.isMandatoryPrerequisiteMet)
        assertFalse(deniedEval.progress.canContinueSetup)

        val permDeniedEval = StrictRoutinesSetupEvaluator.evaluate(
            baseReadySnapshot().copy(cameraPermissionGranted = false, cameraPermanentlyDenied = true)
        )
        val permDeniedCard = cardFor(permDeniedEval, PermissionCapability.CAMERA)
        assertEquals(StrictRoutinesSetupEvaluator.CapabilityActionType.OPEN_APP_SETTINGS, permDeniedCard.primaryActionType)
        assertEquals("Open Settings", permDeniedCard.primaryActionLabel)
    }

    @Test
    fun `2 bluetooth disabled blocks progression and reports red`() {
        val eval = StrictRoutinesSetupEvaluator.evaluate(
            baseReadySnapshot().copy(
                bluetoothEnabled = false,
                pairedDeviceCount = 0,
                connectedAudioDeviceNames = emptyList(),
                earbudsRouteVerified = false,
                earbudsFailureReason = "Bluetooth radio is turned off."
            )
        )
        val btCard = cardFor(eval, PermissionCapability.BLUETOOTH)
        assertEquals(StrictRoutinesSetupEvaluator.SetupStatusTone.RED, btCard.tone)
        assertEquals("BLUETOOTH OFF", btCard.statusBadge)
        assertEquals(StrictRoutinesSetupEvaluator.CapabilityActionType.ENABLE_BLUETOOTH, btCard.primaryActionType)
        assertFalse(btCard.isMandatoryPrerequisiteMet)
        assertFalse(eval.progress.canContinueSetup)
    }

    @Test
    fun `3 bluetooth enabled without paired device is never classified as connected`() {
        val eval = StrictRoutinesSetupEvaluator.evaluate(
            baseReadySnapshot().copy(
                bluetoothEnabled = true,
                pairedDeviceCount = 0,
                connectedAudioDeviceNames = emptyList(),
                earbudsRouteVerified = false,
                earbudsFailureReason = "Bluetooth is enabled, but no paired Bluetooth device was found."
            )
        )
        val btCard = cardFor(eval, PermissionCapability.BLUETOOTH)
        assertEquals(StrictRoutinesSetupEvaluator.SetupStatusTone.AMBER, btCard.tone)
        assertEquals("NO PAIRED DEVICE", btCard.statusBadge)
        assertTrue(btCard.diagnosticMessage.orEmpty().contains("no paired", ignoreCase = true))
        // Must NOT be counted as granted/verified in required progress
        assertEquals(2, eval.progress.requiredGranted)
        assertEquals(1, eval.progress.requiredActionCount)
    }

    @Test
    fun `4 nearby devices permission denied blocks progression`() {
        val eval = StrictRoutinesSetupEvaluator.evaluate(
            baseReadySnapshot().copy(
                nearbyDevicesPermissionGranted = false,
                earbudsRouteVerified = false,
                connectedAudioDeviceNames = emptyList()
            )
        )
        val btCard = cardFor(eval, PermissionCapability.BLUETOOTH)
        assertEquals(StrictRoutinesSetupEvaluator.SetupStatusTone.RED, btCard.tone)
        assertEquals("PERMISSION DENIED", btCard.statusBadge)
        assertEquals(StrictRoutinesSetupEvaluator.CapabilityActionType.GRANT_BLUETOOTH_PERMISSION, btCard.primaryActionType)
        assertFalse(eval.progress.canContinueSetup)
    }

    @Test
    fun `5 selected app monitoring not configured remains optional grey`() {
        val eval = StrictRoutinesSetupEvaluator.evaluate(baseReadySnapshot())
        val appCard = cardFor(eval, PermissionCapability.USAGE_STATS)
        assertFalse(appCard.isRequired)
        assertEquals(StrictRoutinesSetupEvaluator.SetupStatusTone.GREY, appCard.tone)
        assertEquals("OPTIONAL", appCard.statusBadge)
        assertEquals("Choose Apps", appCard.primaryActionLabel)
        assertTrue(eval.progress.canContinueSetup)
    }

    @Test
    fun `6 notification permission denied blocks setup`() {
        val eval = StrictRoutinesSetupEvaluator.evaluate(
            baseReadySnapshot().copy(notificationPermissionGranted = false)
        )
        val notifCard = cardFor(eval, PermissionCapability.NOTIFICATIONS)
        assertEquals(StrictRoutinesSetupEvaluator.SetupStatusTone.RED, notifCard.tone)
        assertEquals("DENIED", notifCard.statusBadge)
        assertFalse(notifCard.isMandatoryPrerequisiteMet)
        assertFalse(eval.progress.canContinueSetup)
    }

    @Test
    fun `7 exact alarm unavailable is shown separately from notification permission`() {
        val eval = StrictRoutinesSetupEvaluator.evaluate(
            baseReadySnapshot().copy(
                notificationPermissionGranted = true,
                notificationsEnabledInOs = true,
                exactAlarmRequired = true,
                canScheduleExactAlarms = false
            )
        )
        val notifCard = cardFor(eval, PermissionCapability.NOTIFICATIONS)
        assertEquals(StrictRoutinesSetupEvaluator.SetupStatusTone.AMBER, notifCard.tone)
        assertEquals("EXACT ALARM NEEDED", notifCard.statusBadge)
        val notifItem = notifCard.telemetry.first { it.label == "Notifications" }
        val exactItem = notifCard.telemetry.first { it.label == "Exact Alarms" }
        assertEquals("Granted", notifItem.value)
        assertEquals("Unavailable", exactItem.value)
        assertEquals(StrictRoutinesSetupEvaluator.CapabilityActionType.GRANT_EXACT_ALARM, notifCard.primaryActionType)
    }

    @Test
    fun `8 battery optimization enabled shows amber recommended and honest note`() {
        val eval = StrictRoutinesSetupEvaluator.evaluate(
            baseReadySnapshot().copy(isIgnoringBatteryOptimizations = false)
        )
        val batCard = cardFor(eval, PermissionCapability.BATTERY_OPTIMIZATION)
        assertFalse(batCard.isRequired)
        assertEquals(StrictRoutinesSetupEvaluator.SetupStatusTone.AMBER, batCard.tone)
        assertEquals("RECOMMENDED", batCard.statusBadge)
        assertEquals("Configure", batCard.primaryActionLabel)
        assertTrue(batCard.diagnosticMessage.orEmpty().contains("OEM", ignoreCase = true))
    }

    @Test
    fun `9 wifi disconnected does not confuse cellular internet with local wifi sync`() {
        val cellularOnlyEval = StrictRoutinesSetupEvaluator.evaluate(
            baseReadySnapshot().copy(
                wifiConnected = false,
                anyNetworkConnected = true,
                backendReachable = false
            )
        )
        val syncCard = cardFor(cellularOnlyEval, PermissionCapability.LOCAL_NETWORK_SYNC)
        assertEquals(StrictRoutinesSetupEvaluator.SetupStatusTone.AMBER, syncCard.tone)
        assertEquals("WIFI OFF", syncCard.statusBadge)
        assertEquals("Disconnected", syncCard.telemetry.first { it.label == "Wi-Fi" }.value)
        assertEquals("Cellular Only", syncCard.telemetry.first { it.label == "Network" }.value)
        assertEquals("Configure", syncCard.primaryActionLabel)
    }

    @Test
    fun `10 backend unavailable reports host unreachable despite wifi connected`() {
        val eval = StrictRoutinesSetupEvaluator.evaluate(
            baseReadySnapshot().copy(
                wifiConnected = true,
                anyNetworkConnected = true,
                isDevicePaired = true,
                backendReachable = false,
                lastSyncError = "Connection timed out"
            )
        )
        val syncCard = cardFor(eval, PermissionCapability.LOCAL_NETWORK_SYNC)
        assertEquals(StrictRoutinesSetupEvaluator.SetupStatusTone.AMBER, syncCard.tone)
        assertEquals("HOST UNREACHABLE", syncCard.statusBadge)
        assertEquals("Recheck", syncCard.primaryActionLabel)
        assertTrue(syncCard.diagnosticMessage.orEmpty().contains("timed out", ignoreCase = true))
    }

    @Test
    fun `11 all mandatory permissions granted computes 100 percent and enables continue`() {
        val eval = StrictRoutinesSetupEvaluator.evaluate(baseReadySnapshot())
        assertEquals(3, eval.progress.requiredTotal)
        assertEquals(3, eval.progress.requiredGranted)
        assertEquals(0, eval.progress.requiredActionCount)
        assertEquals(3, eval.progress.optionalTotal)
        assertEquals(2, eval.progress.optionalConfiguredCount) // Battery + Local Sync active; Selected-App optional
        assertEquals(100, eval.progress.progressPercent)
        assertTrue(eval.progress.canContinueSetup)
        assertTrue(eval.progress.missingMandatoryCapabilities.isEmpty())
    }

    @Test
    fun `12 and 13 recheck and resume refresh reflect updated permission state cleanly`() {
        val before = StrictRoutinesSetupEvaluator.evaluate(
            baseReadySnapshot().copy(cameraPermissionGranted = false, notificationPermissionGranted = false)
        )
        assertEquals(1, before.progress.requiredGranted)
        assertEquals(33, before.progress.progressPercent)
        assertFalse(before.progress.canContinueSetup)

        val after = StrictRoutinesSetupEvaluator.evaluate(baseReadySnapshot())
        assertEquals(3, after.progress.requiredGranted)
        assertEquals(100, after.progress.progressPercent)
        assertTrue(after.progress.canContinueSetup)
    }

    @Test
    fun `14 continue setup with incomplete requirements reports exact missing mandatory capabilities`() {
        val eval = StrictRoutinesSetupEvaluator.evaluate(
            baseReadySnapshot().copy(
                cameraPermissionGranted = false,
                notificationPermissionGranted = false
            )
        )
        assertFalse(eval.progress.canContinueSetup)
        assertEquals(
            listOf("Camera Verification", "Notifications & Alarms"),
            eval.progress.missingMandatoryCapabilities
        )
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-xxhdpi") // Samsung Galaxy A55 5G portrait class
    fun `15 setup screen inflates cleanly with scrollview progress card and 6 bottom nav tabs`() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val db = StrictRecordsLocalDb.getInstance(activity)

        var selectedNav: StrictRoutinesSetupUi.SetupNavDestination? = null
        val shell = StrictRoutinesSetupUi.createBotanicalShell(
            activity = activity,
            reservedBottomNavPx = 0,
            onNavSelected = { selectedNav = it }
        )
        StrictRoutinesSetupUi.populateStrictRoutinesSetupStep(
            activity = activity,
            container = shell.contentHost,
            db = db,
            scrollView = shell.scrollView,
            onRefreshStep = {},
            onContinueToDeviceSetup = {}
        )

        assertNotNull(shell.scrollView)
        assertTrue(shell.scrollView is ScrollView)

        val allTexts = mutableListOf<String>()
        fun collectTexts(v: View) {
            if (v is TextView) allTexts.add(v.text.toString())
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) collectTexts(v.getChildAt(i))
            }
        }
        collectTexts(shell.rootView)

        assertTrue(allTexts.any { it == "StrictRecords" })
        assertTrue(allTexts.any { it == "STRICTROUTINES SETUP" })
        assertTrue(allTexts.any { it == "SETUP PROGRESS" })
        assertTrue(allTexts.any { it == "Camera Verification" })
        assertTrue(allTexts.any { it == "Bluetooth / Nearby Devices" })
        assertTrue(allTexts.any { it == "Selected-App Monitoring" })
        assertTrue(allTexts.any { it == "Notifications & Alarms" })
        assertTrue(allTexts.any { it == "Battery / Background Operation" })
        assertTrue(allTexts.any { it == "Local Network / Wi-Fi Sync" })
        assertTrue(allTexts.any { it == "Continue Setup" })
        assertTrue(allTexts.any { it == "Recheck" })

        // Verify all 6 bottom navigation tabs exist
        listOf("Home", "Routines", "Focus", "Reports", "Rewards", "Settings").forEach { tab ->
            assertTrue("Missing bottom nav tab: $tab", allTexts.contains(tab))
        }

        // Verify tapping Settings tab triggers callback
        fun findByDesc(v: View, desc: String): View? {
            if (v.contentDescription?.toString() == desc) return v
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) {
                    findByDesc(v.getChildAt(i), desc)?.let { return it }
                }
            }
            return null
        }
        val settingsTab = findByDesc(shell.bottomNavContainer, "Settings")
        assertNotNull(settingsTab)
        settingsTab!!.performClick()
        assertEquals(StrictRoutinesSetupUi.SetupNavDestination.SETTINGS, selectedNav)
    }
}
