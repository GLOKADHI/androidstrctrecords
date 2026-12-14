@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

/**
 * Private Supabase Storage client for evidence images (`evidence` bucket).
 * Only uploads binary files to Storage; PostgreSQL stores metadata + `storage_path`.
 */
object SupabaseStorageClient {
    const val BUCKET_EVIDENCE = "evidence"

    data class UploadResult(
        val success: Boolean,
        val storagePath: String = "",
        val error: String = ""
    )

    fun buildEvidencePath(userId: String, date: String, submissionId: String, fileName: String): String {
        val ext = fileName.substringAfterLast('.', "jpg").lowercase().ifBlank { "jpg" }
        val cleanDate = date.replace(Regex("[^0-9-]"), "").ifBlank { "undated" }
        val cleanSub = submissionId.replace(Regex("[^A-Za-z0-9_-]"), "_")
        return "$userId/$cleanDate/$cleanSub.$ext"
    }

    fun uploadEvidenceFile(
        context: Context,
        localFile: File,
        date: String,
        submissionId: String,
        mimeType: String
    ): UploadResult {
        if (!localFile.exists() || localFile.length() <= 0L) {
            return UploadResult(false, error = "Local evidence file missing")
        }
        val baseUrl = SupabaseConfig.getSupabaseUrl(context)
        val apiKey = SupabaseConfig.getPublishableKey(context)
        val token = SupabaseAuthManager.ensureValidAccessToken(context)
            ?: return UploadResult(false, error = "Supabase authentication required")
        val userId = SupabaseAuthManager.currentUserId(context)
        if (userId.isBlank()) return UploadResult(false, error = "Missing user_id")

        val objectPath = buildEvidencePath(userId, date, submissionId, localFile.name)
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL("$baseUrl/storage/v1/object/$BUCKET_EVIDENCE/$objectPath").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 15_000
                readTimeout = 45_000
                instanceFollowRedirects = false
                doOutput = true
                setRequestProperty("apikey", apiKey)
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("Content-Type", mimeType.ifBlank { "image/jpeg" })
                setRequestProperty("x-upsert", "true")
                setFixedLengthStreamingMode(localFile.length())
            }
            conn.outputStream.use { out ->
                localFile.inputStream().use { input ->
                    val buf = ByteArray(16_384)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                    }
                }
            }
            val code = conn.responseCode
            if (code in 200..299) {
                UploadResult(true, storagePath = objectPath)
            } else {
                val err = conn.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                UploadResult(false, error = "Storage upload HTTP $code: $err")
            }
        } catch (e: Exception) {
            UploadResult(false, error = e.message ?: "Storage upload error")
        } finally {
            conn?.disconnect()
        }
    }

    fun createSignedDownloadUrl(context: Context, storagePath: String, expiresInSeconds: Int = 300): String? {
        val baseUrl = SupabaseConfig.getSupabaseUrl(context)
        val apiKey = SupabaseConfig.getPublishableKey(context)
        val token = SupabaseAuthManager.ensureValidAccessToken(context) ?: return null
        val cleanPath = storagePath.trimStart('/')
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL("$baseUrl/storage/v1/object/sign/$BUCKET_EVIDENCE/$cleanPath").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 10_000
                readTimeout = 15_000
                instanceFollowRedirects = false
                doOutput = true
                setRequestProperty("apikey", apiKey)
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use {
                it.write(JSONObject().put("expiresIn", expiresInSeconds).toString())
            }
            if (conn.responseCode !in 200..299) return null
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val signed = JSONObject(body).optString("signedURL")
            if (signed.isBlank()) null
            else if (signed.startsWith("http")) signed
            else "$baseUrl/storage/v1$signed"
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    fun downloadAuthenticatedBytes(context: Context, storagePath: String, maxBytes: Int = 12 * 1024 * 1024): ByteArray? {
        val baseUrl = SupabaseConfig.getSupabaseUrl(context)
        val apiKey = SupabaseConfig.getPublishableKey(context)
        val token = SupabaseAuthManager.ensureValidAccessToken(context) ?: return null
        val cleanPath = storagePath.trimStart('/')
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL("$baseUrl/storage/v1/object/authenticated/$BUCKET_EVIDENCE/$cleanPath").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 30_000
                instanceFollowRedirects = false
                setRequestProperty("apikey", apiKey)
                setRequestProperty("Authorization", "Bearer $token")
            }
            if (conn.responseCode !in 200..299) return null
            conn.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16_384)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    if (out.size() + n > maxBytes) return null
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            }
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }
}
