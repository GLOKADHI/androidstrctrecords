package com.strictrecords.app

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ParentChildSyncAndOwnerTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("strictrecords_app_owner_setup", Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    @Test
    fun ownerRegistrationIsImmutableOnceConfirmedAndUsesVercelPortal() {
        assertFalse(AdminOwnerBootstrapManager.isOwnerRegisteredLocally(context))
        assertEquals("http://strictrecords-admin.vercel.app/", AdminOwnerBootstrapManager.DEFAULT_PORTAL_URL)

        AdminOwnerBootstrapManager.markOwnerRegistered(
            context = context,
            email = "pslaanimationentertainment@gmail.com",
            ownerUid = "owner_uid_1",
            portalUrl = "http://strictrecords-admin.vercel.app/"
        )

        assertTrue(AdminOwnerBootstrapManager.isOwnerRegisteredLocally(context))
        assertEquals("pslaanimationentertainment@gmail.com", AdminOwnerBootstrapManager.ownerEmailLocally(context))
        assertEquals("owner_uid_1", AdminOwnerBootstrapManager.ownerUidLocally(context))

        // Attempted overwrite by a different email must NOT mutate immutable owner email/uid
        AdminOwnerBootstrapManager.markOwnerRegistered(
            context = context,
            email = "attacker@example.com",
            ownerUid = "attacker_uid"
        )
        assertEquals("pslaanimationentertainment@gmail.com", AdminOwnerBootstrapManager.ownerEmailLocally(context))
        assertEquals("owner_uid_1", AdminOwnerBootstrapManager.ownerUidLocally(context))
    }

    @Test
    fun legacyGitHubPortalUrlNormalizedToVercelPortal() {
        context.getSharedPreferences("strictrecords_app_owner_setup", Context.MODE_PRIVATE)
            .edit()
            .putString("portal_url", "https://lokadhithya.github.io/strictrecords-admin-console/")
            .commit()

        assertEquals("http://strictrecords-admin.vercel.app/", AdminOwnerBootstrapManager.portalUrlLocally(context))
    }

    @Test
    fun parentConsentCatalogSeparatesReadAndManagementScopes() {
        val reads = ParentConsentManager.DEFAULT_SCOPE_CATALOG.filter { !it.isManagement }.map { it.id }
        val mgmt = ParentConsentManager.DEFAULT_SCOPE_CATALOG.filter { it.isManagement }.map { it.id }

        assertTrue(reads.containsAll(listOf(
            "profile:read", "points:read", "coins:read", "diet:read", "hydration:read",
            "workouts:read", "sleep:read", "attendance:read", "exams:read", "proofs:read",
            "bookings:read", "schedules:read", "focus:read", "notes:read", "locations:read",
            "devices:read", "browser-monitoring:read", "accessibility:read", "restrictions:read",
            "notifications:read", "chat-history:read", "audit:read", "statistics:read", "reports:read"
        )))
        assertTrue(mgmt.containsAll(listOf("proofs:review", "points:adjust", "schedules:manage", "devices:manage")))
    }
}
