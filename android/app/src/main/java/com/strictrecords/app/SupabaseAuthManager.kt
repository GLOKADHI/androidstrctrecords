@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

/**
 * Manages Supabase Auth identity, JWT access/refresh tokens, and automatic refresh.
 * Credentials are kept in `strictrecords_supabase_auth` (excluded from Auto Backup).
 */
object SupabaseAuthManager {
    private const val TAG = "SupabaseAuth"
    private const val KEY_ACCESS_TOKEN = "access_token"
    private const val KEY_REFRESH_TOKEN = "refresh_token"
    private const val KEY_USER_ID = "user_id"
    private const val KEY_USER_EMAIL = "user_email"
    private const val KEY_EXPIRES_AT_MS = "expires_at_ms"
    private val refreshLock = Any()

    data class AuthResult(
        val success: Boolean,
        val userId: String = "",
        val email: String = "",
        val error: String = ""
    )

    fun isSignedIn(context: Context): Boolean {
        val p = SupabaseConfig.prefs(context)
        return !p.getString(KEY_ACCESS_TOKEN, "").isNullOrBlank() &&
            !p.getString(KEY_USER_ID, "").isNullOrBlank()
    }

    fun currentUserId(context: Context): String =
        SupabaseConfig.prefs(context).getString(KEY_USER_ID, "").orEmpty()

    fun currentUserEmail(context: Context): String =
        SupabaseConfig.prefs(context).getString(KEY_USER_EMAIL, "").orEmpty()

    fun getCachedAccessToken(context: Context): String =
        SupabaseConfig.prefs(context).getString(KEY_ACCESS_TOKEN, "").orEmpty()

    fun signInWithPassword(context: Context, email: String, password: String): AuthResult {
        if (!SupabaseConfig.isConfigured(context)) {
            return AuthResult(false, error = "Supabase URL or publishable key not configured")
        }
        val body = JSONObject()
            .put("email", email.trim())
            .put("password", password)
        return executeTokenRequest(context, "/auth/v1/token?grant_type=password", body)
    }

    fun signUp(context: Context, email: String, password: String, displayName: String = ""): AuthResult {
        if (!SupabaseConfig.isConfigured(context)) {
            return AuthResult(false, error = "Supabase URL or publishable key not configured")
        }
        val body = JSONObject()
            .put("email", email.trim())
            .put("password", password)
        if (displayName.isNotBlank()) {
            body.put("data", JSONObject().put("display_name", displayName.trim()))
        }
        return executeTokenRequest(context, "/auth/v1/signup", body)
    }

    fun ensureValidAccessToken(context: Context): String? {
        if (!SupabaseConfig.isConfigured(context)) return null
        val prefs = SupabaseConfig.prefs(context)
        val token = prefs.getString(KEY_ACCESS_TOKEN, "").orEmpty()
        val refresh = prefs.getString(KEY_REFRESH_TOKEN, "").orEmpty()
        val expiresAt = prefs.getLong(KEY_EXPIRES_AT_MS, 0L)
        if (token.isBlank()) return null

        val now = System.currentTimeMillis()
        if (expiresAt > now + 60_000L) {
            return token
        }
        if (refresh.isBlank()) return token

        synchronized(refreshLock) {
            val freshToken = prefs.getString(KEY_ACCESS_TOKEN, "").orEmpty()
            val freshExp = prefs.getLong(KEY_EXPIRES_AT_MS, 0L)
            if (freshToken.isNotBlank() && freshExp > System.currentTimeMillis() + 60_000L) {
                return freshToken
            }
            val refreshed = executeTokenRequest(
                context,
                "/auth/v1/token?grant_type=refresh_token",
                JSONObject().put("refresh_token", refresh)
            )
            return if (refreshed.success) {
                prefs.getString(KEY_ACCESS_TOKEN, null)
            } else {
                Log.w(TAG, "Token refresh failed: ${refreshed.error}")
                null
            }
        }
    }

    fun signOut(context: Context) {
        val token = getCachedAccessToken(context)
        val baseUrl = SupabaseConfig.getSupabaseUrl(context)
        val apiKey = SupabaseConfig.getPublishableKey(context)
        if (token.isNotBlank() && SupabaseConfig.isConfigured(context)) {
            runCatching {
                val conn = (URL("$baseUrl/auth/v1/logout").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 5_000
                    readTimeout = 5_000
                    instanceFollowRedirects = false
                    setRequestProperty("apikey", apiKey)
                    setRequestProperty("Authorization", "Bearer $token")
                }
                try { conn.responseCode } finally { conn.disconnect() }
            }
        }
        clearSession(context)
    }

    fun clearSession(context: Context) {
        SupabaseConfig.prefs(context).edit()
            .remove(KEY_ACCESS_TOKEN)
            .remove(KEY_REFRESH_TOKEN)
            .remove(KEY_USER_ID)
            .remove(KEY_USER_EMAIL)
            .remove(KEY_EXPIRES_AT_MS)
            .apply()
    }

    private fun executeTokenRequest(context: Context, path: String, payload: JSONObject): AuthResult {
        val baseUrl = SupabaseConfig.getSupabaseUrl(context)
        val apiKey = SupabaseConfig.getPublishableKey(context)
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL("$baseUrl$path").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 10_000
                readTimeout = 15_000
                instanceFollowRedirects = false
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                setRequestProperty("apikey", apiKey)
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(payload.toString()) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val bodyText = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            val json = runCatching { JSONObject(bodyText) }.getOrDefault(JSONObject())
            if (code !in 200..299) {
                val err = json.optString("error_description")
                    .ifBlank { json.optString("msg") }
                    .ifBlank { json.optString("message") }
                    .ifBlank { "HTTP $code" }
                return AuthResult(false, error = err)
            }
            val accessToken = json.optString("access_token")
            val refreshToken = json.optString("refresh_token")
            val expiresInSec = json.optLong("expires_in", 3600L)
            val userObj = json.optJSONObject("user") ?: JSONObject()
            val userId = userObj.optString("id")
            val userEmail = userObj.optString("email")
            if (accessToken.isBlank() || userId.isBlank()) {
                return AuthResult(false, error = "Verification email sent or incomplete auth session")
            }
            SupabaseConfig.prefs(context).edit()
                .putString(KEY_ACCESS_TOKEN, accessToken)
                .putString(KEY_REFRESH_TOKEN, refreshToken)
                .putString(KEY_USER_ID, userId)
                .putString(KEY_USER_EMAIL, userEmail)
                .putLong(KEY_EXPIRES_AT_MS, System.currentTimeMillis() + expiresInSec * 1000L)
                .apply()
            AuthResult(true, userId = userId, email = userEmail)
        } catch (e: Exception) {
            AuthResult(false, error = e.message ?: "Auth network error")
        } finally {
            conn?.disconnect()
        }
    }
}
