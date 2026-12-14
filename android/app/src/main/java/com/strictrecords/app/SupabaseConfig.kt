@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import android.content.SharedPreferences
import java.net.URI

/**
 * Runtime & BuildConfig-backed configuration for Supabase HTTPS / Realtime / Storage.
 * Never holds or accepts a Supabase service-role key on client devices.
 */
object SupabaseConfig {
    const val PREFS_NAME = "strictrecords_supabase_auth"
    private const val KEY_SUPABASE_URL = "supabase_url"
    private const val KEY_PUBLISHABLE_KEY = "supabase_publishable_key"
    private const val KEY_CLOUD_ENABLED = "supabase_cloud_enabled"
    private const val KEY_LEGACY_FALLBACK = "legacy_pc_fallback_enabled"

    fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getSupabaseUrl(context: Context): String {
        val override = prefs(context).getString(KEY_SUPABASE_URL, "").orEmpty().trim()
        val raw = override.ifBlank { BuildConfig.SUPABASE_URL.trim() }
        return raw.trimEnd('/')
    }

    fun getPublishableKey(context: Context): String {
        val override = prefs(context).getString(KEY_PUBLISHABLE_KEY, "").orEmpty().trim()
        return override.ifBlank { BuildConfig.SUPABASE_PUBLISHABLE_KEY.trim() }
    }

    fun isValidSupabaseUrl(url: String): Boolean = try {
        val u = URI(url)
        u.scheme == "https" && !u.host.isNullOrBlank() && u.userInfo == null
    } catch (_: Exception) {
        false
    }

    fun isConfigured(context: Context): Boolean {
        val url = getSupabaseUrl(context)
        val key = getPublishableKey(context)
        return isValidSupabaseUrl(url) && key.isNotBlank() && !key.contains("service_role", ignoreCase = true)
    }

    fun isCloudSyncEnabled(context: Context): Boolean {
        if (!isConfigured(context)) return false
        return prefs(context).getBoolean(KEY_CLOUD_ENABLED, true)
    }

    fun isLegacyFallbackEnabled(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_LEGACY_FALLBACK, true)
    }

    fun shouldSkipLegacyLanScan(context: Context): Boolean {
        return isCloudSyncEnabled(context) && SupabaseAuthManager.isSignedIn(context)
    }

    fun configure(
        context: Context,
        supabaseUrl: String,
        publishableKey: String,
        cloudEnabled: Boolean = true,
        legacyFallbackEnabled: Boolean = true
    ) {
        val cleanUrl = supabaseUrl.trim().trimEnd('/')
        val cleanKey = publishableKey.trim()
        require(isValidSupabaseUrl(cleanUrl)) { "Supabase URL must be a valid https:// origin" }
        require(cleanKey.isNotBlank()) { "Supabase publishable key is required" }
        require(!cleanKey.contains("service_role", ignoreCase = true)) {
            "Service role keys must never be stored on client devices"
        }
        prefs(context).edit()
            .putString(KEY_SUPABASE_URL, cleanUrl)
            .putString(KEY_PUBLISHABLE_KEY, cleanKey)
            .putBoolean(KEY_CLOUD_ENABLED, cloudEnabled)
            .putBoolean(KEY_LEGACY_FALLBACK, legacyFallbackEnabled)
            .apply()
    }

    fun realtimeWebSocketUrl(context: Context): String? {
        val base = getSupabaseUrl(context)
        val key = getPublishableKey(context)
        if (!isValidSupabaseUrl(base) || key.isBlank()) return null
        val uri = URI(base)
        val portPart = if (uri.port > 0 && uri.port != 443) ":${uri.port}" else ""
        val encodedKey = java.net.URLEncoder.encode(key, "UTF-8")
        return "wss://${uri.host}$portPart/realtime/v1/websocket?apikey=$encodedKey&vsn=1.0.0"
    }
}
