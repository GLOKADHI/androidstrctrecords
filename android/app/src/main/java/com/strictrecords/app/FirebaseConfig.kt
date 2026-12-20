@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import android.content.SharedPreferences
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreSettings
import com.google.firebase.firestore.PersistentCacheSettings

/**
 * Runtime, BuildConfig, and `google-services.json` resource-backed configuration
 * for Firebase Auth, Cloud Firestore, and Firebase Storage.
 *
 * Never stores Firebase Admin / Service Account private keys on Android clients.
 */
object FirebaseConfig {
    const val PREFS_NAME = "strictrecords_firebase_auth"
    private const val APP_NAME = "strictrecords_cloud"
    private const val KEY_PROJECT_ID = "firebase_project_id"
    private const val KEY_APP_ID = "firebase_app_id"
    private const val KEY_API_KEY = "firebase_api_key"
    private const val KEY_STORAGE_BUCKET = "firebase_storage_bucket"
    private const val KEY_WORKSPACE_ID = "firebase_workspace_id"
    private const val KEY_CLOUD_ENABLED = "firebase_cloud_enabled"
    private const val KEY_LEGACY_FALLBACK = "firebase_legacy_pc_fallback_enabled"

    @Volatile
    private var lastInitializedSignature: String = ""

    @Volatile
    private var firestorePersistenceConfigured = false

    fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun readGoogleServicesString(context: Context, resName: String): String {
        return runCatching {
            val resId = context.resources.getIdentifier(resName, "string", context.packageName)
            if (resId != 0) context.getString(resId).trim() else ""
        }.getOrDefault("")
    }

    fun hasGoogleServicesJsonCompiled(context: Context): Boolean {
        val appId = readGoogleServicesString(context, "google_app_id")
        val apiKey = readGoogleServicesString(context, "google_api_key")
        val projectId = readGoogleServicesString(context, "project_id")
        return isValidProjectId(projectId) && isValidApiKey(apiKey) && isValidApplicationId(appId)
    }

    fun getProjectId(context: Context): String {
        val override = prefs(context).getString(KEY_PROJECT_ID, "").orEmpty().trim()
        if (override.isNotBlank()) return override
        val buildVal = BuildConfig.FIREBASE_PROJECT_ID.trim()
        if (buildVal.isNotBlank()) return buildVal
        return readGoogleServicesString(context, "project_id")
    }

    fun getApplicationId(context: Context): String {
        val override = prefs(context).getString(KEY_APP_ID, "").orEmpty().trim()
        if (override.isNotBlank()) return override
        val buildVal = BuildConfig.FIREBASE_APP_ID.trim()
        if (buildVal.isNotBlank()) return buildVal
        return readGoogleServicesString(context, "google_app_id")
    }

    fun getApiKey(context: Context): String {
        val override = prefs(context).getString(KEY_API_KEY, "").orEmpty().trim()
        if (override.isNotBlank()) return override
        val buildVal = BuildConfig.FIREBASE_API_KEY.trim()
        if (buildVal.isNotBlank()) return buildVal
        return readGoogleServicesString(context, "google_api_key")
    }

    fun getStorageBucket(context: Context): String {
        val override = prefs(context).getString(KEY_STORAGE_BUCKET, "").orEmpty().trim()
        if (override.isNotBlank()) return override
        val buildVal = BuildConfig.FIREBASE_STORAGE_BUCKET.trim()
        if (buildVal.isNotBlank()) return buildVal
        val gsVal = readGoogleServicesString(context, "google_storage_bucket")
        if (gsVal.isNotBlank()) return gsVal
        val pid = getProjectId(context)
        return if (isValidProjectId(pid)) "$pid.firebasestorage.app" else ""
    }

    fun getMessagingSenderId(context: Context): String {
        val buildValue = BuildConfig.FIREBASE_MESSAGING_SENDER_ID.trim()
        if (buildValue.isNotBlank()) return buildValue
        return readGoogleServicesString(context, "gcm_defaultSenderId")
    }

    fun getDefaultWebClientId(context: Context): String {
        return readGoogleServicesString(context, "default_web_client_id")
    }

    fun setWorkspaceId(context: Context, workspaceId: String, pinnedByPairCode: Boolean = false) {
        val cleanWs = sanitizeWorkspaceId(workspaceId)
        prefs(context).edit()
            .putString(KEY_WORKSPACE_ID, cleanWs)
            .putBoolean("firebase_workspace_pinned_by_pair", pinnedByPairCode)
            .apply()
    }

    fun isWorkspacePinnedByPairCode(context: Context): Boolean =
        prefs(context).getBoolean("firebase_workspace_pinned_by_pair", false)

    fun getWorkspaceId(context: Context): String {
        val override = prefs(context).getString(KEY_WORKSPACE_ID, "").orEmpty().trim()
        val signedUid = FirebaseAuthManager.currentUserId(context).trim()
        if (override.isNotBlank()) {
            val cleanOverride = sanitizeWorkspaceId(override)
            if (isWorkspacePinnedByPairCode(context) || signedUid.isBlank() || cleanOverride != "user_lok") {
                return cleanOverride
            }
        }
        if (signedUid.isNotBlank() && signedUid != "user_lok") {
            val cleanUid = sanitizeWorkspaceId(signedUid)
            prefs(context).edit().putString(KEY_WORKSPACE_ID, cleanUid).apply()
            return cleanUid
        }
        val buildVal = BuildConfig.FIREBASE_WORKSPACE_ID.trim()
        if (buildVal.isNotBlank() && buildVal != "user_lok") return sanitizeWorkspaceId(buildVal)
        val regUser = runCatching {
            StrictRecordsLocalDb.getInstance(context).getDeviceRegistration()?.optString("account_id").orEmpty()
        }.getOrDefault("")
        if (regUser.isNotBlank()) return sanitizeWorkspaceId(regUser)
        if (buildVal.isNotBlank()) return sanitizeWorkspaceId(buildVal)
        return "user_lok"
    }

    fun sanitizeWorkspaceId(raw: String): String {
        val clean = raw.trim().replace(Regex("[^A-Za-z0-9._-]"), "_")
        return clean.ifBlank { "user_lok" }
    }

    fun isValidProjectId(projectId: String): Boolean {
        val s = projectId.trim()
        return s.length in 4..64 && s.matches(Regex("^[a-z0-9][a-z0-9-]{2,62}[a-z0-9]$"))
    }

    fun isValidApiKey(apiKey: String): Boolean {
        val s = apiKey.trim()
        return s.length >= 20 &&
            !s.contains(" ") &&
            !s.contains("private_key", ignoreCase = true) &&
            !s.contains("BEGIN PRIVATE KEY", ignoreCase = true)
    }

    fun isValidApplicationId(appId: String): Boolean {
        val s = appId.trim()
        // Firebase mobile/web App IDs look like "1:123456789012:android:abcdef123456"
        return s.isNotBlank() && s.contains(":") && !s.contains(" ")
    }

    fun isConfigured(context: Context): Boolean {
        return isValidProjectId(getProjectId(context)) &&
            isValidApiKey(getApiKey(context)) &&
            isValidApplicationId(getApplicationId(context))
    }

    fun isCloudSyncEnabled(context: Context): Boolean {
        if (!isConfigured(context)) return false
        return prefs(context).getBoolean(KEY_CLOUD_ENABLED, true)
    }

    fun isLegacyFallbackEnabled(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_LEGACY_FALLBACK, true)
    }

    fun shouldSkipLegacyLanScan(context: Context): Boolean {
        return isCloudSyncEnabled(context) &&
            FirebaseAuthManager.isSignedIn(context) &&
            !isLegacyFallbackEnabled(context)
    }

    fun configure(
        context: Context,
        projectId: String,
        applicationId: String,
        apiKey: String,
        storageBucket: String = "",
        workspaceId: String = "user_lok",
        cloudEnabled: Boolean = true,
        legacyFallbackEnabled: Boolean = true
    ) {
        val cleanPid = projectId.trim()
        val cleanAppId = applicationId.trim()
        val cleanApiKey = apiKey.trim()
        val cleanBucket = storageBucket.trim().ifBlank { "$cleanPid.appspot.com" }
        val cleanWorkspace = sanitizeWorkspaceId(workspaceId)

        require(isValidProjectId(cleanPid)) {
            "Invalid Firebase Project ID (must be lowercase letters, digits, or hyphens)"
        }
        require(isValidApplicationId(cleanAppId)) {
            "Invalid Firebase App ID (expected format like 1:123456789:android:abc123)"
        }
        require(isValidApiKey(cleanApiKey)) {
            "Invalid Firebase Web API Key"
        }

        prefs(context).edit()
            .putString(KEY_PROJECT_ID, cleanPid)
            .putString(KEY_APP_ID, cleanAppId)
            .putString(KEY_API_KEY, cleanApiKey)
            .putString(KEY_STORAGE_BUCKET, cleanBucket)
            .putString(KEY_WORKSPACE_ID, cleanWorkspace)
            .putBoolean(KEY_CLOUD_ENABLED, cloudEnabled)
            .putBoolean(KEY_LEGACY_FALLBACK, legacyFallbackEnabled)
            .apply()
        lastInitializedSignature = ""
        FirebaseStorageClient.resetStorageBucketCircuitBreaker(context)
    }

    fun clearConfiguration(context: Context) {
        prefs(context).edit()
            .remove(KEY_PROJECT_ID)
            .remove(KEY_APP_ID)
            .remove(KEY_API_KEY)
            .remove(KEY_STORAGE_BUCKET)
            .remove(KEY_WORKSPACE_ID)
            .putBoolean(KEY_CLOUD_ENABLED, false)
            .apply()
        lastInitializedSignature = ""
        FirebaseStorageClient.resetStorageBucketCircuitBreaker(context)
    }

    /**
     * Applies non-secret Firebase client configuration supplied by the paired PC backend
     * (`/api/sync/firebase/public_config` or heartbeat payload) so Android users never
     * have to manually copy-paste API keys or Project IDs inside the APK.
     */
    fun applyPublicConfigFromBackend(context: Context, json: org.json.JSONObject): Boolean {
        val pid = json.optString("project_id", "").trim()
        val appId = json.optString("app_id", "").trim()
        val apiKey = json.optString("api_key", "").trim()
        val bucket = json.optString("storage_bucket", "").trim()
        val ws = json.optString("workspace_id", "").trim()
        val isReady = json.optBoolean("configured", pid.isNotBlank() && apiKey.isNotBlank())
        if (!isReady || !isValidProjectId(pid) || !isValidApiKey(apiKey)) return false
        val nativeAndroidAppId = readGoogleServicesString(context, "google_app_id")
        val effectiveAppId = when {
            isValidApplicationId(nativeAndroidAppId) -> nativeAndroidAppId
            isValidApplicationId(appId) -> appId
            else -> "1:000000000000:android:$pid"
        }
        val effectiveWs = if (isWorkspacePinnedByPairCode(context) || ws.isBlank()) {
            getWorkspaceId(context)
        } else {
            ws
        }
        return runCatching {
            configure(
                context = context,
                projectId = pid,
                applicationId = effectiveAppId,
                apiKey = apiKey,
                storageBucket = bucket,
                workspaceId = effectiveWs,
                cloudEnabled = true,
                legacyFallbackEnabled = true
            )
            true
        }.getOrDefault(false)
    }

    /**
     * Silently pulls public Firebase client configuration from the paired PC/server if the APK
     * is not already configured via `google-services.json` or BuildConfig.
     */
    fun tryAutoConfigureFromBackend(context: Context): Boolean {
        if (isConfigured(context)) return true
        val appCtx = context.applicationContext
        val base = runCatching {
            StrictRecordsLocalDb.getInstance(appCtx).discoverServerEndpoint(appCtx, scanLan = false)
        }.getOrNull()?.trimEnd('/') ?: return false
        if (base.isBlank()) return false
        var conn: java.net.HttpURLConnection? = null
        return try {
            conn = (java.net.URL("$base/api/sync/firebase/public_config").openConnection() as java.net.HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 4_000
                readTimeout = 4_000
            }
            if (conn.responseCode !in 200..299) return false
            val raw = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val json = org.json.JSONObject(raw)
            applyPublicConfigFromBackend(appCtx, json)
        } catch (_: Exception) {
            false
        } finally {
            conn?.disconnect()
        }
    }

    @Synchronized
    fun getOrInitFirebaseApp(context: Context): FirebaseApp? {
        val appCtx = context.applicationContext
        if (!isConfigured(appCtx)) return null

        val pid = getProjectId(appCtx)
        val appId = getApplicationId(appCtx)
        val apiKey = getApiKey(appCtx)
        val bucket = getStorageBucket(appCtx)
        val senderId = getMessagingSenderId(appCtx)
        val sig = "$pid|$appId|$apiKey|$bucket|$senderId"

        // If default app already initialized from google-services.json and matches config, reuse it
        val existingDefault = FirebaseApp.getApps(appCtx).firstOrNull { it.name == FirebaseApp.DEFAULT_APP_NAME }
        if (existingDefault != null &&
            existingDefault.options.projectId == pid &&
            existingDefault.options.applicationId == appId &&
            existingDefault.options.apiKey == apiKey
        ) {
            return existingDefault
        }

        val existingNamed = FirebaseApp.getApps(appCtx).firstOrNull { it.name == APP_NAME }
        if (existingNamed != null && sig == lastInitializedSignature) {
            return existingNamed
        }

        existingNamed?.let { runCatching { it.delete() } }

        val options = FirebaseOptions.Builder()
            .setProjectId(pid)
            .setApplicationId(appId)
            .setApiKey(apiKey)
            .apply {
                if (bucket.isNotBlank()) setStorageBucket(bucket)
                if (senderId.isNotBlank()) setGcmSenderId(senderId)
            }
            .build()

        return runCatching {
            FirebaseApp.initializeApp(appCtx, options, APP_NAME).also {
                lastInitializedSignature = sig
                firestorePersistenceConfigured = false
            }
        }.getOrNull()
    }

    @Synchronized
    fun getFirestore(context: Context): FirebaseFirestore? {
        val app = getOrInitFirebaseApp(context) ?: return null
        return runCatching {
            val fs = FirebaseFirestore.getInstance(app)
            if (!firestorePersistenceConfigured) {
                runCatching {
                    fs.firestoreSettings = FirebaseFirestoreSettings.Builder()
                        .setLocalCacheSettings(PersistentCacheSettings.newBuilder().build())
                        .build()
                    firestorePersistenceConfigured = true
                }.onFailure { err ->
                    if (err.message?.contains("terminated", ignoreCase = true) == true) {
                        firestorePersistenceConfigured = false
                    }
                }
            }
            fs
        }.getOrNull()
    }
}
