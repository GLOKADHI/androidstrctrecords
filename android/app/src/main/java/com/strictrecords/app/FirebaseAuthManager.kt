@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import android.util.Log
import com.google.android.gms.tasks.Tasks
import com.google.firebase.auth.FirebaseAuth
import java.util.concurrent.TimeUnit

/**
 * Manages Firebase Authentication identity (Email/Password and Anonymous sign-in),
 * cached UID, and ID token refresh for Firestore & Firebase Storage access.
 */
object FirebaseAuthManager {
    private const val TAG = "FirebaseAuth"
    private const val KEY_USER_ID = "fb_user_id"
    private const val KEY_USER_EMAIL = "fb_user_email"
    private const val KEY_IS_ANONYMOUS = "fb_is_anonymous"
    private const val KEY_ID_TOKEN = "fb_id_token"
    private const val KEY_TOKEN_EXPIRES_MS = "fb_token_expires_ms"

    data class AuthResult(
        val success: Boolean,
        val userId: String = "",
        val email: String = "",
        val isAnonymous: Boolean = false,
        val error: String = ""
    )

    private fun getAuth(context: Context): FirebaseAuth? {
        val app = FirebaseConfig.getOrInitFirebaseApp(context) ?: return null
        return runCatching { FirebaseAuth.getInstance(app) }.getOrNull()
    }

    fun isSignedIn(context: Context): Boolean {
        val sdkUid = getAuth(context)?.currentUser?.uid
        if (!sdkUid.isNullOrBlank()) return true
        return FirebaseConfig.prefs(context).getString(KEY_USER_ID, "").orEmpty().isNotBlank()
    }

    fun currentUserId(context: Context): String {
        val sdkUid = getAuth(context)?.currentUser?.uid
        if (!sdkUid.isNullOrBlank()) return sdkUid
        return FirebaseConfig.prefs(context).getString(KEY_USER_ID, "").orEmpty()
    }

    fun currentUserEmail(context: Context): String {
        val sdkEmail = getAuth(context)?.currentUser?.email
        if (!sdkEmail.isNullOrBlank()) return sdkEmail
        return FirebaseConfig.prefs(context).getString(KEY_USER_EMAIL, "").orEmpty()
    }

    fun isAnonymous(context: Context): Boolean {
        val user = getAuth(context)?.currentUser
        if (user != null) return user.isAnonymous
        return FirebaseConfig.prefs(context).getBoolean(KEY_IS_ANONYMOUS, false)
    }

    fun signInWithPassword(context: Context, email: String, password: String): AuthResult {
        val auth = getAuth(context)
            ?: return AuthResult(false, error = "Firebase project not configured")
        return try {
            val res = Tasks.await(auth.signInWithEmailAndPassword(email.trim(), password), 15, TimeUnit.SECONDS)
            val user = res.user ?: return AuthResult(false, error = "Firebase returned no user")
            persistUserSnapshot(context, user.uid, user.email.orEmpty(), user.isAnonymous)
            if (!FirebaseConfig.isWorkspacePinnedByPairCode(context)) {
                FirebaseConfig.setWorkspaceId(context, user.uid, pinnedByPairCode = false)
            }
            AuthResult(true, userId = user.uid, email = user.email.orEmpty(), isAnonymous = user.isAnonymous)
        } catch (e: Exception) {
            val msg = e.cause?.message ?: e.message ?: "Firebase sign-in failed"
            Log.w(TAG, "signInWithPassword failed: $msg")
            AuthResult(false, error = msg)
        }
    }

    fun signUp(context: Context, email: String, password: String): AuthResult {
        val auth = getAuth(context)
            ?: return AuthResult(false, error = "Firebase project not configured")
        return try {
            val res = Tasks.await(auth.createUserWithEmailAndPassword(email.trim(), password), 15, TimeUnit.SECONDS)
            val user = res.user ?: return AuthResult(false, error = "Firebase returned no user")
            persistUserSnapshot(context, user.uid, user.email.orEmpty(), user.isAnonymous)
            if (!FirebaseConfig.isWorkspacePinnedByPairCode(context)) {
                FirebaseConfig.setWorkspaceId(context, user.uid, pinnedByPairCode = false)
            }
            AuthResult(true, userId = user.uid, email = user.email.orEmpty(), isAnonymous = user.isAnonymous)
        } catch (e: Exception) {
            val msg = e.cause?.message ?: e.message ?: "Firebase sign-up failed"
            Log.w(TAG, "signUp failed: $msg")
            AuthResult(false, error = msg)
        }
    }

    fun signInAnonymously(context: Context): AuthResult {
        val auth = getAuth(context)
            ?: return AuthResult(false, error = "Firebase project not configured")
        return try {
            val existing = auth.currentUser
            val user = if (existing != null) {
                existing
            } else {
                Tasks.await(auth.signInAnonymously(), 15, TimeUnit.SECONDS).user
            } ?: return AuthResult(false, error = "Firebase anonymous sign-in failed")
            persistUserSnapshot(context, user.uid, user.email.orEmpty(), user.isAnonymous)
            if (!FirebaseConfig.isWorkspacePinnedByPairCode(context) &&
                FirebaseConfig.prefs(context).getString("firebase_workspace_id", "").isNullOrBlank()
            ) {
                FirebaseConfig.setWorkspaceId(context, user.uid, pinnedByPairCode = false)
            }
            AuthResult(true, userId = user.uid, email = user.email.orEmpty(), isAnonymous = user.isAnonymous)
        } catch (e: Exception) {
            val msg = e.cause?.message ?: e.message ?: "Firebase anonymous sign-in failed"
            Log.w(TAG, "signInAnonymously failed: $msg")
            AuthResult(false, error = msg)
        }
    }

    fun sendPasswordReset(context: Context, email: String): AuthResult {
        val cleanEmail = email.trim()
        if (cleanEmail.isBlank() || !cleanEmail.contains("@")) {
            return AuthResult(false, error = "Enter a valid email address first.")
        }
        val auth = getAuth(context)
            ?: return AuthResult(false, error = "Firebase project not configured")
        return try {
            Tasks.await(auth.sendPasswordResetEmail(cleanEmail), 15, TimeUnit.SECONDS)
            AuthResult(true, email = cleanEmail)
        } catch (e: Exception) {
            val msg = e.cause?.message ?: e.message ?: "Could not send password reset email"
            Log.w(TAG, "sendPasswordReset failed: $msg")
            AuthResult(false, error = msg)
        }
    }

    fun ensureValidIdToken(context: Context, forceRefresh: Boolean = false): String? {
        val auth = getAuth(context) ?: return null
        val user = auth.currentUser ?: return null
        return try {
            val res = Tasks.await(user.getIdToken(forceRefresh), 12, TimeUnit.SECONDS)
            val token = res.token
            if (!token.isNullOrBlank()) {
                FirebaseConfig.prefs(context).edit()
                    .putString(KEY_ID_TOKEN, token)
                    .putLong(KEY_TOKEN_EXPIRES_MS, res.expirationTimestamp * 1000L)
                    .apply()
            }
            token
        } catch (e: Exception) {
            Log.w(TAG, "getIdToken failed: ${e.message}")
            null
        }
    }

    fun signOut(context: Context) {
        val app = context.applicationContext
        FirebaseNotificationPushManager.unregisterCurrentDevice(app) {
            runCatching { getAuth(app)?.signOut() }
            GoogleSignInCoordinator.clearSessionSnapshot(app)
            FirebaseConfig.prefs(app).edit()
                .remove(KEY_USER_ID)
                .remove(KEY_USER_EMAIL)
                .remove(KEY_IS_ANONYMOUS)
                .remove(KEY_ID_TOKEN)
                .remove(KEY_TOKEN_EXPIRES_MS)
                .apply()
        }
    }

    internal fun syncSnapshotCache(context: Context, snap: GoogleSignInCoordinator.PersistedSessionSnapshot) {
        persistUserSnapshot(context, snap.uid, snap.email, snap.isAnonymous)
        if (snap.idToken.isNotBlank()) {
            FirebaseConfig.prefs(context).edit()
                .putString(KEY_ID_TOKEN, snap.idToken)
                .putLong(KEY_TOKEN_EXPIRES_MS, snap.expiresAtMs)
                .apply()
        }
    }

    fun restoreSessionOnStartup(context: Context): AuthResult {
        return GoogleSignInCoordinator.restoreSessionOnStartup(context)
    }

    private fun persistUserSnapshot(context: Context, uid: String, email: String, isAnon: Boolean) {
        FirebaseConfig.prefs(context).edit()
            .putString(KEY_USER_ID, uid)
            .putString(KEY_USER_EMAIL, email)
            .putBoolean(KEY_IS_ANONYMOUS, isAnon)
            .apply()
    }
}
