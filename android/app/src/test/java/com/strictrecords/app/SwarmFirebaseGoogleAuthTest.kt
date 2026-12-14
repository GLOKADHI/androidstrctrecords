package com.strictrecords.app

import android.content.Context
import android.content.ContextWrapper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SwarmFirebaseGoogleAuthTest {

    private val memoryVault = object : GoogleSignInCoordinator.SessionVault {
        var storedJson: String? = null
        override fun write(context: Context, json: String) { storedJson = json }
        override fun read(context: Context): String? = storedJson
        override fun clear(context: Context) { storedJson = null }
    }

    private lateinit var mockContext: Context

    @Before
    fun setUp() {
        mockContext = object : ContextWrapper(null) {
            override fun getPackageName(): String = "com.strictrecords.app"
            override fun getApplicationContext(): Context = this
        }
        GoogleSignInCoordinator.setSessionVaultForTesting(memoryVault)
    }

    @After
    fun tearDown() {
        GoogleSignInCoordinator.setSessionVaultForTesting(null)
    }

    @Test
    fun allSixLoginStatesMatchSharedContract() {
        assertEquals(
            listOf(
                "Connecting to Google",
                "Authenticating",
                "Firebase session established",
                "Restoring session",
                "Login failed",
                "Offline"
            ),
            GoogleSignInCoordinator.FirebaseLoginState.entries.map { it.label }
        )
    }

    @Test
    fun certDigestFormatting_formatsColonSeparatedUppercaseHex() {
        val sample = "StrictRecordsTestCert".toByteArray(Charsets.UTF_8)
        val sha1 = GoogleSignInCoordinator.formatCertDigest(sample, "SHA-1")
        val sha256 = GoogleSignInCoordinator.formatCertDigest(sample, "SHA-256")
        assertTrue(sha1.matches(Regex("^([0-9A-F]{2}:){19}[0-9A-F]{2}$")))
        assertTrue(sha256.matches(Regex("^([0-9A-F]{2}:){31}[0-9A-F]{2}$")))
    }

    @Test
    fun sessionVaultPersistsAndRestoresCachedOfflineIdentityWithoutWiping() {
        val snap = GoogleSignInCoordinator.PersistedSessionSnapshot(
            uid = "fb_uid_lok_001",
            email = "lok@strictrecords.app",
            displayName = "Lok",
            providerId = "google.com",
            idToken = "tok_123",
            expiresAtMs = System.currentTimeMillis() + 3_600_000L,
            isAnonymous = false
        )
        GoogleSignInCoordinator.persistSessionSnapshot(mockContext, snap)
        assertNotNull(memoryVault.storedJson)

        val res = GoogleSignInCoordinator.restoreSessionOnStartup(mockContext, forceOnlineCheck = false)
        assertTrue(res.success)
        assertEquals("fb_uid_lok_001", res.userId)
        assertEquals(GoogleSignInCoordinator.FirebaseLoginState.OFFLINE, GoogleSignInCoordinator.getCurrentState())

        val clearedTest = GoogleSignInCoordinator.loadSessionSnapshot(mockContext)
        assertEquals("lok@strictrecords.app", clearedTest?.email)

        GoogleSignInCoordinator.clearSessionSnapshot(mockContext)
        assertEquals(null, GoogleSignInCoordinator.loadSessionSnapshot(mockContext))
    }

    @Test
    fun missingWebClientDiagnosticSurfacesDetectedSha1() {
        val diag = GoogleSignInCoordinator.validateOAuthConfiguration(
            context = mockContext,
            explicitWebClientId = "",
            explicitSha1s = listOf("AA:BB:CC:DD"),
            explicitSha256s = listOf("11:22:33:44")
        )
        assertFalse(diag.hasWebOAuthClient)
        assertEquals("AA:BB:CC:DD", diag.primarySha1)
        val msg = GoogleSignInCoordinator.mapAuthFailure(
            IllegalStateException("invalid_request: Unable to verify client."),
            diag
        )
        assertTrue(msg.contains("AA:BB:CC:DD"))
        assertTrue(msg.contains("Firebase Console"))
    }
}
