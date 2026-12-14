@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import com.google.android.gms.tasks.Tasks
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.OAuthProvider
import org.json.JSONObject
import java.security.KeyStore
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Shared Firebase + Google Authentication Coordinator for Android.
 *
 * Implements:
 * - Exact 6-state login status machine shared with Windows Desktop:
 *   "Connecting to Google", "Authenticating", "Firebase session established",
 *   "Restoring session", "Login failed", "Offline".
 * - Package name, Firebase project ID, default_web_client_id, and runtime signing
 *   certificate SHA-1/SHA-256 fingerprint validation.
 * - Android Keystore AES-GCM encrypted session persistence & startup session restoration.
 * - Cross-device unified Firebase UID binding (never creating duplicate user profiles).
 */
object GoogleSignInCoordinator {

    private const val TAG = "GoogleSignInCoord"
    private const val KEYSTORE_ALIAS = "StrictRecordsFirebaseSessionKey"
    private const val PREF_ENCRYPTED_SESSION = "fb_encrypted_session_blob"
    private const val PREF_FALLBACK_SESSION = "fb_plain_test_session_blob"

    enum class FirebaseLoginState(val label: String) {
        CONNECTING_TO_GOOGLE("Connecting to Google"),
        AUTHENTICATING("Authenticating"),
        FIREBASE_SESSION_ESTABLISHED("Firebase session established"),
        RESTORING_SESSION("Restoring session"),
        LOGIN_FAILED("Login failed"),
        OFFLINE("Offline")
    }

    data class OAuthConfigValidation(
        val projectId: String,
        val packageName: String,
        val appId: String,
        val apiKeyPresent: Boolean,
        val webClientId: String,
        val sha1Fingerprints: List<String>,
        val sha256Fingerprints: List<String>,
        val issues: List<String>,
        val isFirebaseCoreReady: Boolean,
        val hasWebOAuthClient: Boolean
    ) {
        val primarySha1: String get() = sha1Fingerprints.firstOrNull().orEmpty()
        val primarySha256: String get() = sha256Fingerprints.firstOrNull().orEmpty()
        val diagnosticSummary: String
            get() = buildString {
                append("Project=").append(projectId.ifBlank { "MISSING" })
                append(" · Pkg=").append(packageName.ifBlank { "MISSING" })
                append(" · WebClient=").append(if (hasWebOAuthClient) "OK" else "MISSING")
                if (primarySha1.isNotBlank()) append(" · SHA1=").append(primarySha1)
            }
    }

    data class PersistedSessionSnapshot(
        val uid: String,
        val email: String,
        val displayName: String,
        val providerId: String,
        val idToken: String,
        val expiresAtMs: Long,
        val isAnonymous: Boolean
    )

    interface SessionVault {
        fun write(context: Context, json: String)
        fun read(context: Context): String?
        fun clear(context: Context)
    }

    private object AndroidKeystoreVault : SessionVault {
        private fun getOrCreateKey(): SecretKey? {
            return runCatching {
                val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
                val existing = ks.getKey(KEYSTORE_ALIAS, null) as? SecretKey
                if (existing != null) return existing
                val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
                val spec = KeyGenParameterSpec.Builder(
                    KEYSTORE_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build()
                gen.init(spec)
                gen.generateKey()
            }.getOrNull()
        }

        override fun write(context: Context, json: String) {
            val key = getOrCreateKey()
            if (key == null) {
                FirebaseConfig.prefs(context).edit()
                    .putString(PREF_FALLBACK_SESSION, Base64.encodeToString(json.toByteArray(Charsets.UTF_8), Base64.NO_WRAP))
                    .apply()
                return
            }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            val enc = cipher.doFinal(json.toByteArray(Charsets.UTF_8))
            val combined = ByteArray(1 + iv.size + enc.size)
            combined[0] = iv.size.toByte()
            System.arraycopy(iv, 0, combined, 1, iv.size)
            System.arraycopy(enc, 0, combined, 1 + iv.size, enc.size)
            FirebaseConfig.prefs(context).edit()
                .putString(PREF_ENCRYPTED_SESSION, Base64.encodeToString(combined, Base64.NO_WRAP))
                .remove(PREF_FALLBACK_SESSION)
                .apply()
        }

        override fun read(context: Context): String? {
            val prefs = FirebaseConfig.prefs(context)
            val encB64 = prefs.getString(PREF_ENCRYPTED_SESSION, null)
            if (!encB64.isNullOrBlank()) {
                val key = getOrCreateKey() ?: return null
                return runCatching {
                    val combined = Base64.decode(encB64, Base64.NO_WRAP)
                    val ivLen = combined[0].toInt() and 0xFF
                    val iv = combined.copyOfRange(1, 1 + ivLen)
                    val payload = combined.copyOfRange(1 + ivLen, combined.size)
                    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                    cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
                    String(cipher.doFinal(payload), Charsets.UTF_8)
                }.getOrNull()
            }
            val fallbackB64 = prefs.getString(PREF_FALLBACK_SESSION, null) ?: return null
            return runCatching {
                String(Base64.decode(fallbackB64, Base64.NO_WRAP), Charsets.UTF_8)
            }.getOrNull()
        }

        override fun clear(context: Context) {
            FirebaseConfig.prefs(context).edit()
                .remove(PREF_ENCRYPTED_SESSION)
                .remove(PREF_FALLBACK_SESSION)
                .apply()
        }
    }

    @Volatile
    private var currentState: FirebaseLoginState = FirebaseLoginState.OFFLINE

    @Volatile
    private var lastErrorMessage: String = ""

    @Volatile
    private var customVaultForTesting: SessionVault? = null

    private val stateListeners = mutableSetOf<(FirebaseLoginState, String) -> Unit>()

    fun setSessionVaultForTesting(vault: SessionVault?) {
        customVaultForTesting = vault
    }

    private fun activeVault(): SessionVault = customVaultForTesting ?: AndroidKeystoreVault

    fun getCurrentState(): FirebaseLoginState = currentState

    fun getLastError(): String = lastErrorMessage

    fun addStateListener(listener: (FirebaseLoginState, String) -> Unit) {
        synchronized(stateListeners) { stateListeners.add(listener) }
    }

    fun removeStateListener(listener: (FirebaseLoginState, String) -> Unit) {
        synchronized(stateListeners) { stateListeners.remove(listener) }
    }

    internal fun transitionState(state: FirebaseLoginState, error: String = "") {
        currentState = state
        lastErrorMessage = error
        val snapshot = synchronized(stateListeners) { stateListeners.toList() }
        snapshot.forEach { runCatching { it(state, error) } }
    }

    fun formatCertDigest(certBytes: ByteArray, algorithm: String): String {
        val digest = MessageDigest.getInstance(algorithm).digest(certBytes)
        return digest.joinToString(":") { b -> "%02X".format(b.toInt() and 0xFF) }
    }

    fun getSigningCertFingerprints(context: Context): Pair<List<String>, List<String>> {
        return runCatching {
            val pm = context.packageManager
            val pkg = context.packageName
            val sigs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val info = pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES)
                val sInfo = info.signingInfo
                if (sInfo == null) emptyList()
                else if (sInfo.hasMultipleSigners()) sInfo.apkContentsSigners.toList()
                else sInfo.signingCertificateHistory.toList()
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES).signatures?.toList().orEmpty()
            }
            val sha1s = sigs.map { formatCertDigest(it.toByteArray(), "SHA-1") }.distinct()
            val sha256s = sigs.map { formatCertDigest(it.toByteArray(), "SHA-256") }.distinct()
            sha1s to sha256s
        }.getOrElse { emptyList<String>() to emptyList() }
    }

    fun validateOAuthConfiguration(
        context: Context,
        explicitWebClientId: String? = null,
        explicitSha1s: List<String>? = null,
        explicitSha256s: List<String>? = null
    ): OAuthConfigValidation {
        val pid = runCatching { FirebaseConfig.getProjectId(context) }.getOrDefault("")
        val appId = runCatching { FirebaseConfig.getApplicationId(context) }.getOrDefault("")
        val apiKey = runCatching { FirebaseConfig.getApiKey(context) }.getOrDefault("")
        val pkg = runCatching { context.packageName }.getOrDefault("")
        val webClientId = (explicitWebClientId ?: FirebaseConfig.getDefaultWebClientId(context)).trim()
        val (sha1s, sha256s) = if (explicitSha1s != null && explicitSha256s != null) {
            explicitSha1s to explicitSha256s
        } else {
            getSigningCertFingerprints(context)
        }

        val issues = mutableListOf<String>()
        if (!FirebaseConfig.isValidProjectId(pid)) issues += "Firebase project_id is invalid or missing."
        if (!FirebaseConfig.isValidApplicationId(appId)) issues += "google_app_id is invalid or missing."
        if (!FirebaseConfig.isValidApiKey(apiKey)) issues += "google_api_key is invalid or missing."
        if (pkg != "com.strictrecords.app") issues += "Unexpected Android packageName '$pkg' (expected com.strictrecords.app)."
        val hasWebClient = webClientId.endsWith(".apps.googleusercontent.com")
        if (!hasWebClient) {
            issues += "Web OAuth client (default_web_client_id / oauth_client type=3) is missing from google-services.json."
        }
        if (sha1s.isEmpty()) {
            issues += "Unable to read APK signing certificate SHA-1 fingerprint."
        }

        return OAuthConfigValidation(
            projectId = pid,
            packageName = pkg,
            appId = appId,
            apiKeyPresent = FirebaseConfig.isValidApiKey(apiKey),
            webClientId = webClientId,
            sha1Fingerprints = sha1s,
            sha256Fingerprints = sha256s,
            issues = issues,
            isFirebaseCoreReady = FirebaseConfig.isValidProjectId(pid) &&
                FirebaseConfig.isValidApplicationId(appId) &&
                FirebaseConfig.isValidApiKey(apiKey),
            hasWebOAuthClient = hasWebClient
        )
    }

    fun isNetworkAvailable(context: Context): Boolean {
        return runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val net = cm.activeNetwork ?: return false
                val caps = cm.getNetworkCapabilities(net) ?: return false
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            } else {
                @Suppress("DEPRECATION")
                cm.activeNetworkInfo?.isConnected == true
            }
        }.getOrDefault(true)
    }

    fun persistSessionSnapshot(context: Context, snapshot: PersistedSessionSnapshot) {
        val payload = JSONObject().apply {
            put("uid", snapshot.uid)
            put("email", snapshot.email)
            put("display_name", snapshot.displayName)
            put("provider_id", snapshot.providerId)
            put("id_token", snapshot.idToken)
            put("expires_at_ms", snapshot.expiresAtMs)
            put("is_anonymous", snapshot.isAnonymous)
        }.toString()
        activeVault().write(context, payload)
    }

    fun loadSessionSnapshot(context: Context): PersistedSessionSnapshot? {
        val raw = activeVault().read(context) ?: return null
        return runCatching {
            val json = JSONObject(raw)
            val uid = json.optString("uid", "").trim()
            if (uid.isBlank()) return null
            PersistedSessionSnapshot(
                uid = uid,
                email = json.optString("email", ""),
                displayName = json.optString("display_name", ""),
                providerId = json.optString("provider_id", "google.com"),
                idToken = json.optString("id_token", ""),
                expiresAtMs = json.optLong("expires_at_ms", 0L),
                isAnonymous = json.optBoolean("is_anonymous", false)
            )
        }.getOrNull()
    }

    fun clearSessionSnapshot(context: Context) {
        activeVault().clear(context)
        transitionState(FirebaseLoginState.OFFLINE, "")
    }

    private fun finalizeFirebaseUser(context: Context, user: FirebaseUser, token: String, expiresAtMs: Long) {
        val email = user.email.orEmpty().trim()
        val display = user.displayName.orEmpty().ifBlank { email }
        val snap = PersistedSessionSnapshot(
            uid = user.uid,
            email = email,
            displayName = display,
            providerId = "google.com",
            idToken = token,
            expiresAtMs = expiresAtMs,
            isAnonymous = user.isAnonymous
        )
        persistSessionSnapshot(context, snap)
        FirebaseAuthManager.syncSnapshotCache(context, snap)
        // Cross-device unified UID: bind workspace directly to Firebase UID unless paired by cloud code
        if (!FirebaseConfig.isWorkspacePinnedByPairCode(context)) {
            FirebaseConfig.setWorkspaceId(context, user.uid, pinnedByPairCode = false)
        }
        runCatching {
            val localDb = StrictRecordsLocalDb.getInstance(context)
            localDb.setConfigValue("active_firebase_uid", user.uid)
            localDb.migrateLegacyAccountScopeToUid(user.uid)
        }
        transitionState(FirebaseLoginState.FIREBASE_SESSION_ESTABLISHED, "")
    }

    fun restoreSessionOnStartup(context: Context, forceOnlineCheck: Boolean = isNetworkAvailable(context)): FirebaseAuthManager.AuthResult {
        transitionState(FirebaseLoginState.RESTORING_SESSION, "")
        val cached = loadSessionSnapshot(context)
        val app = runCatching { FirebaseConfig.getOrInitFirebaseApp(context) }.getOrNull()
        val sdkUser = runCatching { app?.let { FirebaseAuth.getInstance(it).currentUser } }.getOrNull()

        if (!forceOnlineCheck) {
            val uid = sdkUser?.uid ?: cached?.uid.orEmpty()
            val email = sdkUser?.email ?: cached?.email.orEmpty()
            return if (uid.isNotBlank()) {
                transitionState(FirebaseLoginState.OFFLINE, "Offline — using persisted encrypted Firebase identity.")
                FirebaseAuthManager.AuthResult(true, userId = uid, email = email, isAnonymous = cached?.isAnonymous ?: false)
            } else {
                transitionState(FirebaseLoginState.OFFLINE, "Offline — sign in required.")
                FirebaseAuthManager.AuthResult(false, error = "Offline — no persisted session.")
            }
        }

        if (sdkUser != null) {
            return try {
                val res = Tasks.await(sdkUser.getIdToken(false), 10, TimeUnit.SECONDS)
                val token = res.token.orEmpty()
                if (token.isBlank()) throw IllegalStateException("Empty Firebase ID token")
                finalizeFirebaseUser(context, sdkUser, token, res.expirationTimestamp * 1000L)
                FirebaseAuthManager.AuthResult(true, userId = sdkUser.uid, email = sdkUser.email.orEmpty(), isAnonymous = sdkUser.isAnonymous)
            } catch (e: Exception) {
                if (e is FirebaseNetworkException || !isNetworkAvailable(context)) {
                    transitionState(FirebaseLoginState.OFFLINE, "Offline while refreshing session.")
                    FirebaseAuthManager.AuthResult(true, userId = sdkUser.uid, email = sdkUser.email.orEmpty())
                } else {
                    val msg = mapAuthFailure(e, validateOAuthConfiguration(context))
                    transitionState(FirebaseLoginState.LOGIN_FAILED, msg)
                    FirebaseAuthManager.AuthResult(false, error = msg)
                }
            }
        }

        if (cached != null && cached.expiresAtMs > System.currentTimeMillis() + 60_000L && cached.idToken.isNotBlank()) {
            FirebaseAuthManager.syncSnapshotCache(context, cached)
            if (!FirebaseConfig.isWorkspacePinnedByPairCode(context)) {
                FirebaseConfig.setWorkspaceId(context, cached.uid, pinnedByPairCode = false)
            }
            transitionState(FirebaseLoginState.FIREBASE_SESSION_ESTABLISHED, "")
            return FirebaseAuthManager.AuthResult(true, userId = cached.uid, email = cached.email, isAnonymous = cached.isAnonymous)
        }

        transitionState(FirebaseLoginState.OFFLINE, "")
        return FirebaseAuthManager.AuthResult(false, error = "No active Firebase session")
    }

    fun signInWithGoogleIdToken(context: Context, idToken: String, accessToken: String? = null): FirebaseAuthManager.AuthResult {
        transitionState(FirebaseLoginState.AUTHENTICATING, "")
        if (!isNetworkAvailable(context)) {
            transitionState(FirebaseLoginState.OFFLINE, "Device is offline. Connect to the internet to complete Google Sign-In.")
            return FirebaseAuthManager.AuthResult(false, error = "Offline")
        }
        val app = runCatching { FirebaseConfig.getOrInitFirebaseApp(context) }.getOrNull()
        val auth = runCatching { app?.let { FirebaseAuth.getInstance(it) } }.getOrNull()
        if (auth == null) {
            val diag = validateOAuthConfiguration(context)
            val err = "Firebase Auth not configured (${diag.diagnosticSummary})"
            transitionState(FirebaseLoginState.LOGIN_FAILED, err)
            return FirebaseAuthManager.AuthResult(false, error = err)
        }

        return try {
            val cred = GoogleAuthProvider.getCredential(idToken, accessToken)
            val res = Tasks.await(auth.signInWithCredential(cred), 15, TimeUnit.SECONDS)
            val user = res.user ?: throw IllegalStateException("Firebase returned null user")
            val tokRes = Tasks.await(user.getIdToken(false), 10, TimeUnit.SECONDS)
            finalizeFirebaseUser(context, user, tokRes.token.orEmpty(), tokRes.expirationTimestamp * 1000L)
            FirebaseAuthManager.AuthResult(true, userId = user.uid, email = user.email.orEmpty(), isAnonymous = user.isAnonymous)
        } catch (e: Exception) {
            val msg = mapAuthFailure(e, validateOAuthConfiguration(context))
            Log.w(TAG, "signInWithGoogleIdToken failed: $msg")
            transitionState(FirebaseLoginState.LOGIN_FAILED, msg)
            FirebaseAuthManager.AuthResult(false, error = msg)
        }
    }

    /**
     * Launches Firebase's Chrome Custom Tab OAuth Sign-In for Google (`google.com`),
     * avoiding Play Services `DEVELOPER_ERROR` / missing Web Client crashes on devices
     * or debug APKs, while surfacing exact SHA-1 / OAuth config diagnostics if Firebase rejects.
     */
    fun startGoogleSignIn(activity: Activity, onComplete: (FirebaseAuthManager.AuthResult) -> Unit) {
        val ctx = activity.applicationContext
        val validation = validateOAuthConfiguration(ctx)
        if (!validation.isFirebaseCoreReady) {
            val msg = "Firebase configuration incomplete: ${validation.issues.joinToString("; ")}"
            transitionState(FirebaseLoginState.LOGIN_FAILED, msg)
            onComplete(FirebaseAuthManager.AuthResult(false, error = msg))
            return
        }
        if (!isNetworkAvailable(ctx)) {
            transitionState(FirebaseLoginState.OFFLINE, "Device is offline. Connect to internet before signing in with Google.")
            onComplete(FirebaseAuthManager.AuthResult(false, error = "Offline"))
            return
        }

        val app = FirebaseConfig.getOrInitFirebaseApp(ctx)
        val auth = runCatching { app?.let { FirebaseAuth.getInstance(it) } }.getOrNull()
        if (auth == null) {
            val msg = "Unable to initialize FirebaseAuth."
            transitionState(FirebaseLoginState.LOGIN_FAILED, msg)
            onComplete(FirebaseAuthManager.AuthResult(false, error = msg))
            return
        }

        transitionState(FirebaseLoginState.CONNECTING_TO_GOOGLE, "")
        val provider = OAuthProvider.newBuilder("google.com")
            .addCustomParameter("prompt", "select_account")
            .setScopes(listOf("email", "profile"))
            .build()

        auth.startActivityForSignInWithProvider(activity, provider)
            .addOnSuccessListener { authResult ->
                completeGoogleSignInResult(activity, authResult, onComplete)
            }
            .addOnFailureListener { exc ->
                val state = if (exc is FirebaseNetworkException || !isNetworkAvailable(ctx)) {
                    FirebaseLoginState.OFFLINE
                } else {
                    FirebaseLoginState.LOGIN_FAILED
                }
                val msg = mapAuthFailure(exc, validation)
                Log.w(TAG, "Google OAuth login failed: $msg")
                transitionState(state, msg)
                onComplete(FirebaseAuthManager.AuthResult(false, error = msg))
            }
    }

    /**
     * Checks whether FirebaseAuth has a pending OAuth AuthResult (for example when Android
     * recreated the activity or returned home during the browser/Custom Tab redirect) and
     * completes session/token/workspace persistence if present.
     */
    fun checkPendingAuthResult(activity: Activity, onComplete: ((Boolean, String?) -> Unit)? = null) {
        val ctx = activity.applicationContext
        val app = FirebaseConfig.getOrInitFirebaseApp(ctx) ?: return
        val auth = runCatching { FirebaseAuth.getInstance(app) }.getOrNull() ?: return
        val pendingTask = auth.pendingAuthResult ?: return
        val validation = validateOAuthConfiguration(ctx)
        pendingTask
            .addOnSuccessListener { authResult ->
                completeGoogleSignInResult(activity, authResult) { result ->
                    onComplete?.invoke(result.success, result.error)
                }
            }
            .addOnFailureListener { exc ->
                val state = if (exc is FirebaseNetworkException || !isNetworkAvailable(ctx)) {
                    FirebaseLoginState.OFFLINE
                } else {
                    FirebaseLoginState.LOGIN_FAILED
                }
                val msg = mapAuthFailure(exc, validation)
                Log.w(TAG, "Pending Google OAuth login failed: $msg")
                transitionState(state, msg)
                onComplete?.invoke(false, msg)
            }
    }

    private fun completeGoogleSignInResult(
        activity: Activity,
        authResult: com.google.firebase.auth.AuthResult,
        onComplete: (FirebaseAuthManager.AuthResult) -> Unit
    ) {
        val ctx = activity.applicationContext
        transitionState(FirebaseLoginState.AUTHENTICATING, "")
        val user = authResult.user
        if (user == null) {
            transitionState(FirebaseLoginState.LOGIN_FAILED, "Google sign-in returned no Firebase user.")
            onComplete(FirebaseAuthManager.AuthResult(false, error = "No user returned"))
            return
        }
        Thread({
            val tokenRes = runCatching { Tasks.await(user.getIdToken(false), 10, TimeUnit.SECONDS) }.getOrNull()
            finalizeFirebaseUser(
                ctx,
                user,
                tokenRes?.token.orEmpty(),
                (tokenRes?.expirationTimestamp ?: 0L) * 1000L
            )
            activity.runOnUiThread {
                onComplete(
                    FirebaseAuthManager.AuthResult(
                        true,
                        userId = user.uid,
                        email = user.email.orEmpty(),
                        isAnonymous = user.isAnonymous
                    )
                )
            }
        }, "Firebase-GoogleFinalize").start()
    }

    internal fun mapAuthFailure(exc: Throwable, validation: OAuthConfigValidation): String {
        val raw = exc.cause?.message ?: exc.message ?: "Google authentication error"
        val lower = raw.lowercase()
        val code = (exc as? FirebaseAuthException)?.errorCode.orEmpty()
        return when {
            lower.contains("canceled") || lower.contains("cancelled") ->
                "Sign-in cancelled by user."
            lower.contains("unable to verify client") ||
                lower.contains("invalid_request") ||
                lower.contains("unauthorized_client") ||
                code == "ERROR_OPERATION_NOT_ALLOWED" ->
                "Google OAuth client verification failed (${validation.diagnosticSummary}). Register Android SHA-1 (${validation.primarySha1}) and enable Google Sign-In in Firebase Console."
            lower.contains("network") ->
                "Network unavailable while contacting Google / Firebase."
            else -> raw
        }
    }
}
