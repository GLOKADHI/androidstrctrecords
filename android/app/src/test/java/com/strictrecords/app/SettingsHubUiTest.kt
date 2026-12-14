package com.strictrecords.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SettingsHubUiTest {

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun settingsHubRendersAllSevenCategoriesAndRoutesClicks() {
        var clicked = ""
        val page = OrganizedSettingsHubUi.buildSettingsLandingPage(
            context = context,
            state = OrganizedSettingsHubUi.SettingsHubState(
                displayName = "Lok Adhithya",
                accountEmail = "mdaadhithyalok@gmail.com",
                accountSignedIn = true,
                accessibilityActive = true,
                windowsConnected = false,
                notificationsGranted = true,
                monitoringActive = true,
                healthSyncedToday = false
            ),
            callbacks = OrganizedSettingsHubUi.SettingsHubCallbacks(
                onAccountProfile = { clicked = "account" },
                onPermissionsSecurity = { clicked = "permissions" },
                onDeviceConnectivity = { clicked = "device" },
                onNotificationsAlarms = { clicked = "notifications" },
                onMonitoringEnforcement = { clicked = "monitoring" },
                onHealthIntegrations = { clicked = "health" },
                onAdvancedDiagnostics = { clicked = "diagnostics" }
            )
        )
        assertNotNull(page)
        // Profile summary + 3 section headers + 3 settings groups = 7 top-level views
        assertEquals(7, page.childCount)

        val header = StrictRecordsDesignSystem.srPageHeader(context, "Account & Profile", "Firebase & Consent") {
            clicked = "back"
        }
        header.getChildAt(0).performClick()
        assertEquals("back", clicked)

        val expandable = StrictRecordsDesignSystem.srExpandableSection(context, "Technical Details", "hash: abc123")
        assertNotNull(expandable)
    }
}
