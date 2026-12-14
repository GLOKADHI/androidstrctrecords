@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.io.BufferedReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Server-authoritative, one-time StrictRecords APK owner registration.
 *
 * The verified owner email & UID are stored immutably in Firestore
 * (`strictrecordsAppAdmin/owner`) via the Vercel backend. The local preference is
 * only a client cache and prevents normal APK settings from modifying ownership.
 */
object AdminOwnerBootstrapManager {
    private const val PREFS = "strictrecords_app_owner_setup"
    private const val KEY_OWNER_REGISTERED = "owner_registered"
    private const val KEY_OWNER_EMAIL = "owner_email"
    private const val KEY_OWNER_UID = "owner_uid"
    private const val KEY_PORTAL_URL = "portal_url"
    private const val KEY_PROMPT_SHOWN = "registration_prompt_shown"

    const val DEFAULT_PORTAL_URL = "http://strictrecords-admin.vercel.app/"
    private const val DEFAULT_API_BASE = "https://strictrecords-admin.vercel.app"
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 15_000

    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    data class Status(
        val ownerRegistered: Boolean,
        val registrationOpen: Boolean,
        val setupConfigured: Boolean,
        val ownerEmail: String,
        val message: String,
        val portalUrl: String
    ) {
        companion object {
            fun unavailable(message: String) = Status(
                ownerRegistered = false,
                registrationOpen = false,
                setupConfigured = false,
                ownerEmail = "",
                message = message,
                portalUrl = DEFAULT_PORTAL_URL
            )
        }
    }

    data class ClaimResult(
        val success: Boolean,
        val ownerUid: String = "",
        val ownerEmail: String = "",
        val portalUrl: String = DEFAULT_PORTAL_URL,
        val message: String = ""
    )

    fun apiBaseUrl(): String {
        val buildBase = BuildConfig.STRICTRECORDS_ADMIN_API_BASE_URL.trim().trimEnd('/')
        return if (buildBase.startsWith("https://")) buildBase else DEFAULT_API_BASE
    }

    private fun bootstrapEndpoint(): String = "${apiBaseUrl()}/api/mobile/admin-bootstrap"

    fun isOwnerRegisteredLocally(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_OWNER_REGISTERED, false)

    fun ownerEmailLocally(context: Context): String =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_OWNER_EMAIL, "").orEmpty()

    fun ownerUidLocally(context: Context): String =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_OWNER_UID, "").orEmpty()

    fun portalUrlLocally(context: Context): String {
        val raw = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_PORTAL_URL, DEFAULT_PORTAL_URL).orEmpty().trim()
        return if (raw.isBlank() || raw.contains("lokadhithya.github.io", ignoreCase = true)) {
            DEFAULT_PORTAL_URL
        } else {
            raw
        }
    }

    fun wasRegistrationPromptShown(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_PROMPT_SHOWN, false)

    fun markRegistrationPromptShown(context: Context) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_PROMPT_SHOWN, true).apply()
    }

    /**
     * Persists immutable owner metadata locally. Once a non-blank ownerEmail is
     * confirmed, normal APK calls cannot overwrite it with a different email.
     */
    fun markOwnerRegistered(
        context: Context,
        email: String,
        ownerUid: String = "",
        portalUrl: String = DEFAULT_PORTAL_URL
    ) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val existingEmail = prefs.getString(KEY_OWNER_EMAIL, "").orEmpty().trim().lowercase(Locale.US)
        val existingUid = prefs.getString(KEY_OWNER_UID, "").orEmpty().trim()
        val incomingEmail = email.trim().lowercase(Locale.US)
        val incomingUid = ownerUid.trim()

        val finalEmail = if (existingEmail.isNotBlank()) existingEmail else incomingEmail
        val finalUid = if (existingUid.isNotBlank()) existingUid else incomingUid
        val cleanPortal = portalUrl.trim().takeIf {
            it.isNotBlank() && !it.contains("lokadhithya.github.io", ignoreCase = true)
        } ?: DEFAULT_PORTAL_URL

        prefs.edit()
            .putBoolean(KEY_OWNER_REGISTERED, true)
            .putString(KEY_OWNER_EMAIL, finalEmail)
            .putString(KEY_OWNER_UID, finalUid)
            .putString(KEY_PORTAL_URL, cleanPortal)
            .putBoolean(KEY_PROMPT_SHOWN, true)
            .apply()
    }

    fun refreshStatus(context: Context, callback: (Status) -> Unit) {
        io.execute {
            val status = try {
                val connection = URL(bootstrapEndpoint()).openConnection() as HttpURLConnection
                connection.requestMethod = "GET"
                connection.connectTimeout = CONNECT_TIMEOUT_MS
                connection.readTimeout = READ_TIMEOUT_MS
                connection.setRequestProperty("Accept", "application/json")
                val code = connection.responseCode
                val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
                connection.disconnect()
                val json = JSONObject(body.ifBlank { "{}" })
                if (code !in 200..299) {
                    Status.unavailable(json.optString("message").ifBlank { "Could not verify app owner registration ($code)." })
                } else {
                    Status(
                        ownerRegistered = json.optBoolean("ownerRegistered", false),
                        registrationOpen = json.optBoolean("registrationOpen", false),
                        setupConfigured = json.optBoolean("setupConfigured", false),
                        ownerEmail = json.optString("ownerEmail", ""),
                        message = json.optString("message", "Owner registration status checked."),
                        portalUrl = json.optString("portalUrl", DEFAULT_PORTAL_URL).ifBlank { DEFAULT_PORTAL_URL }
                    )
                }
            } catch (error: Exception) {
                Status.unavailable(
                    "Could not reach StrictRecords registration service. Connect to the internet and retry. " +
                        (error.message ?: "")
                )
            }
            main.post { callback(status) }
        }
    }

    fun claimOwner(context: Context, firebaseIdToken: String, callback: (ClaimResult) -> Unit) {
        io.execute {
            val result = try {
                val connection = URL(bootstrapEndpoint()).openConnection() as HttpURLConnection
                connection.requestMethod = "POST"
                connection.connectTimeout = CONNECT_TIMEOUT_MS
                connection.readTimeout = READ_TIMEOUT_MS
                connection.doOutput = true
                connection.setRequestProperty("Authorization", "Bearer $firebaseIdToken")
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.setRequestProperty("Accept", "application/json")

                val payload = JSONObject().apply {
                    put("appId", "com.strictrecords.app")
                    put("appVersion", BuildConfig.VERSION_NAME)
                    put("platform", "ANDROID")
                }
                OutputStreamWriter(connection.outputStream, Charsets.UTF_8).use { it.write(payload.toString()) }

                val code = connection.responseCode
                val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                val body = stream?.bufferedReader()?.use(BufferedReader::readText).orEmpty()
                connection.disconnect()
                val json = JSONObject(body.ifBlank { "{}" })
                val message = json.optString("message").ifBlank {
                    "Owner registration failed (HTTP $code)."
                }
                if (code in 200..299 && json.optBoolean("ownerRegistered", false)) {
                    ClaimResult(
                        success = true,
                        ownerUid = json.optString("ownerUid"),
                        ownerEmail = json.optString("ownerEmail"),
                        portalUrl = json.optString("portalUrl", DEFAULT_PORTAL_URL).ifBlank { DEFAULT_PORTAL_URL },
                        message = message
                    )
                } else {
                    ClaimResult(false, message = message)
                }
            } catch (error: Exception) {
                ClaimResult(
                    false,
                    message = "Could not contact the owner registration service. " + (error.message ?: "")
                )
            }
            main.post { callback(result) }
        }
    }
}
