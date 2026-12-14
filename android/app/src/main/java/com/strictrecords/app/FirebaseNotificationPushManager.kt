package com.strictrecords.app

import android.content.Context
import android.util.Log
import com.google.firebase.FirebaseApp
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.SetOptions
import com.google.firebase.functions.FirebaseFunctions
import com.google.firebase.messaging.FirebaseMessaging
import java.security.MessageDigest

/** Registers the signed-in Android installation for server-sent StrictRecords alerts. */
object FirebaseNotificationPushManager {
    private const val TAG = "StrictRecordsPush"
    private const val PREFS = "strictrecords_notification_push"
    private const val REGION = "us-central1"

    fun registerCurrentDevice(context: Context, workspaceId: String? = null, deviceId: String? = null) {
        val appContext = context.applicationContext
        if (!FirebaseConfig.isCloudSyncEnabled(appContext) || !FirebaseAuthManager.isSignedIn(appContext)) return
        val firebaseApp = FirebaseConfig.getOrInitFirebaseApp(appContext) ?: return
        val defaultApp = runCatching { FirebaseApp.getInstance() }.getOrNull() ?: return
        if (defaultApp.options.projectId != firebaseApp.options.projectId ||
            defaultApp.options.applicationId != firebaseApp.options.applicationId) {
            Log.w(TAG, "FCM token registration skipped because the default messaging app does not match the active Firebase project")
            return
        }
        FirebaseMessaging.getInstance().token
            .addOnSuccessListener { token -> registerToken(appContext, token, workspaceId, deviceId) }
            .addOnFailureListener { error -> Log.w(TAG, "Could not obtain FCM token: ${error.message}") }
    }

    fun registerToken(context: Context, token: String, workspaceId: String? = null, deviceId: String? = null) {
        val appContext = context.applicationContext
        if (token.length !in 20..4096 || !FirebaseAuthManager.isSignedIn(appContext)) return
        val uid = FirebaseAuthManager.currentUserId(appContext).trim()
        val ws = FirebaseConfig.sanitizeWorkspaceId(workspaceId?.takeIf { it.isNotBlank() } ?: FirebaseConfig.getWorkspaceId(appContext))
        val db = StrictRecordsLocalDb.getInstance(appContext)
        val device = (deviceId?.takeIf { it.isNotBlank() } ?: db.getDeviceId()).trim().replace(Regex("[^A-Za-z0-9_-]"), "_").take(128)
        if (uid.isBlank() || device.isBlank()) return
        val tokenHash = MessageDigest.getInstance("SHA-256").digest(token.toByteArray()).joinToString("") { "%02x".format(it) }
        val registrationKey = "$ws|$device|$tokenHash"
        val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getString("last_registration_key", "") == registrationKey) return
        val firestore = FirebaseConfig.getFirestore(appContext) ?: return
        val registration = mapOf(
            "device_id" to device,
            "auth_uid" to uid,
            "workspace_id" to ws,
            "platform" to "ANDROID",
            "fcm_token" to token,
            "enabled" to true,
            "app_version" to BuildConfig.VERSION_NAME,
            "updated_at" to FieldValue.serverTimestamp()
        )
        firestore.collection("workspaces").document(ws)
            .collection("notification_devices").document(device)
            .set(registration, SetOptions.merge())
            .addOnSuccessListener { prefs.edit().putString("last_registration_key", registrationKey).apply() }
            .addOnFailureListener { error -> Log.w(TAG, "FCM token registration was rejected: ${error.message}") }
    }

    fun recordOpened(context: Context, notificationId: String) {
        val appContext = context.applicationContext
        if (notificationId.isBlank() || !FirebaseAuthManager.isSignedIn(appContext)) return
        val firebaseApp = FirebaseConfig.getOrInitFirebaseApp(appContext) ?: return
        val workspaceId = FirebaseConfig.getWorkspaceId(appContext)
        runCatching {
            FirebaseFunctions.getInstance(firebaseApp, REGION)
                .getHttpsCallable("recordNotificationOpen")
                .call(mapOf("workspace_id" to workspaceId, "notification_id" to notificationId.take(160)))
                .addOnFailureListener { error -> Log.w(TAG, "Notification read receipt could not be sent: ${error.message}") }
        }.onFailure { Log.w(TAG, "Notification read receipt could not be sent: ${it.message}") }
    }

    fun recordPosted(context: Context, notificationId: String) {
        val appContext = context.applicationContext
        if (notificationId.isBlank() || !FirebaseAuthManager.isSignedIn(appContext)) return
        val firebaseApp = FirebaseConfig.getOrInitFirebaseApp(appContext) ?: return
        val workspaceId = FirebaseConfig.getWorkspaceId(appContext)
        runCatching {
            FirebaseFunctions.getInstance(firebaseApp, REGION)
                .getHttpsCallable("recordNotificationPosted")
                .call(mapOf("workspace_id" to workspaceId, "notification_id" to notificationId.take(160)))
                .addOnFailureListener { error -> Log.w(TAG, "Notification post receipt could not be sent: ${error.message}") }
        }.onFailure { Log.w(TAG, "Notification post receipt could not be sent: ${it.message}") }
    }

    fun unregisterCurrentDevice(context: Context, onComplete: () -> Unit) {
        val appContext = context.applicationContext
        val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.edit().remove("last_registration_key").apply()
        if (!FirebaseAuthManager.isSignedIn(appContext)) {
            onComplete()
            return
        }
        val workspace = FirebaseConfig.sanitizeWorkspaceId(FirebaseConfig.getWorkspaceId(appContext))
        val db = StrictRecordsLocalDb.getInstance(appContext)
        val device = runCatching { db.getDeviceId() }.getOrDefault("").trim()
            .replace(Regex("[^A-Za-z0-9_-]"), "_").take(128)
        val firestore = FirebaseConfig.getFirestore(appContext)
        if (device.isBlank() || firestore == null) {
            onComplete()
            return
        }
        firestore.collection("workspaces").document(workspace)
            .collection("notification_devices").document(device)
            .update(mapOf("enabled" to false, "updated_at" to FieldValue.serverTimestamp()))
            .addOnCompleteListener { onComplete() }
    }
}
