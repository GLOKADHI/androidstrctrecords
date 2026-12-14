@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.util.Log
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** A pinned, SHA-256 verified model; never accept a partial download as ready. */
object OnDeviceModelStore {
    private const val TAG = "OnDeviceModelStore"
    const val FILE_NAME = "gemma-4-E2B-it.litertlm"
    const val SIZE = 2588147712L
    const val SHA256 = "181938105e0eefd105961417e8da75903eacda102c4fce9ce90f50b97139a63c"
    const val URL = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/3d48132a00cf76de57d926de30f5c5c5ed9b8c0d/$FILE_NAME"
    private val executor = Executors.newSingleThreadExecutor()
    private val verifying = AtomicBoolean(false)
    private const val PREFS = "strictrecords_on_device_ai_v1"
    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun modelFile(c: Context): File = File(c.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: c.filesDir, FILE_NAME)
    fun enabled(c: Context) = prefs(c).getBoolean("enabled", true)
    fun setEnabled(c: Context, value: Boolean) { prefs(c).edit().putBoolean("enabled", value).apply() }
    fun isReady(c: Context): Boolean {
        val f = modelFile(c)
        return enabled(c) && f.isFile && f.length() == SIZE && prefs(c).getString("verified_sha", "") == SHA256 &&
            prefs(c).getLong("verified_mtime", -1) == f.lastModified()
    }

    /** Synchronously verifies an already-downloaded exact-size model file on a worker thread. */
    fun ensureVerifiedBlocking(c: Context): Boolean {
        val app = c.applicationContext
        if (isReady(app)) return true
        if (!enabled(app)) return false
        val f = modelFile(app)
        if (!f.isFile || f.length() != SIZE) return false
        if (!verifying.compareAndSet(false, true)) {
            val deadline = System.currentTimeMillis() + 25_000L
            while (verifying.get() && System.currentTimeMillis() < deadline) {
                runCatching { Thread.sleep(150L) }
            }
            return isReady(app)
        }
        return try {
            val actualHash = hash(f)
            if (actualHash == SHA256) {
                prefs(app).edit()
                    .putString("verified_sha", SHA256)
                    .putLong("verified_mtime", f.lastModified())
                    .remove("download_id")
                    .remove("last_error")
                    .apply()
                true
            } else {
                prefs(app).edit().remove("verified_sha").putString("last_error", "Model checksum mismatch; retry download").apply()
                false
            }
        } catch (e: Exception) {
            Log.w(TAG, "Offline Gemma verification failed: ${e.message}")
            false
        } finally {
            verifying.set(false)
        }
    }
    fun status(c: Context): String {
        if (!enabled(c)) return "Disabled"
        if (verifying.get()) return "Verifying model checksum…"
        if (isReady(c)) return if (OnDeviceAiFallback.verifiedAt(c) > 0L)
            "Model verified · image test passed on this phone" else "Model installed · image test not yet verified"
        val id = prefs(c).getLong("download_id", -1)
        if (id > 0) {
            val dm = c.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            dm.query(DownloadManager.Query().setFilterById(id))?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val state = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                    val reason = cursor.getColumnIndex(DownloadManager.COLUMN_REASON)
                        .takeIf { it >= 0 }?.let { cursor.getInt(it) } ?: 0
                    val bytes = cursor.getColumnIndex(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
                        .takeIf { it >= 0 }?.let { cursor.getLong(it) } ?: 0L
                    when (state) {
                        DownloadManager.STATUS_SUCCESSFUL -> {
                            verifyAsync(c)
                            return "Download complete · verifying…"
                        }
                        DownloadManager.STATUS_PAUSED -> {
                            val detail = describePauseReason(reason)
                            val msg = "Download paused (${bytes / 1024 / 1024} / ${SIZE / 1024 / 1024} MB) · $detail"
                            prefs(c).edit().putString("last_error", msg).apply()
                            Log.w(TAG, "Gemma download paused: id=$id reason=$reason ($detail)")
                            return msg
                        }
                        DownloadManager.STATUS_FAILED -> {
                            val detail = describeErrorReason(reason)
                            val msg = "Download failed ($detail) · Retry Download (no model is active)"
                            prefs(c).edit().putString("last_error", msg).apply()
                            Log.e(TAG, "Gemma download failed: id=$id reason=$reason ($detail)")
                            return msg
                        }
                        DownloadManager.STATUS_PENDING -> {
                            return "Queued for download (${bytes / 1024 / 1024} / ${SIZE / 1024 / 1024} MB · Wi-Fi / Mobile data)…"
                        }
                        DownloadManager.STATUS_RUNNING -> {
                            return "Downloading ${bytes / 1024 / 1024} / ${SIZE / 1024 / 1024} MB · Wi-Fi / Mobile data"
                        }
                    }
                }
            }
        }
        return prefs(c).getString("last_error", null) ?: "Model not installed · PC-off fallback unavailable"
    }

    private fun describePauseReason(reason: Int): String = when (reason) {
        DownloadManager.PAUSED_QUEUED_FOR_WIFI -> "Waiting for Wi-Fi (tap Download or Repair to allow Mobile Data)"
        DownloadManager.PAUSED_WAITING_FOR_NETWORK -> "Waiting for network connection"
        DownloadManager.PAUSED_WAITING_TO_RETRY -> "Interrupted by CDN/network; retrying"
        else -> "Paused (code $reason)"
    }

    private fun describeErrorReason(reason: Int): String = when (reason) {
        DownloadManager.ERROR_INSUFFICIENT_SPACE -> "Insufficient storage (>=3.1 GB needed)"
        DownloadManager.ERROR_CANNOT_RESUME -> "CDN URL expired/reset; cannot resume 2.59 GB transfer"
        DownloadManager.ERROR_HTTP_DATA_ERROR -> "HTTP stream error from Hugging Face Xet CDN"
        DownloadManager.ERROR_UNHANDLED_HTTP_CODE -> "Unhandled HTTP redirect/status"
        DownloadManager.ERROR_FILE_ALREADY_EXISTS -> "Stale partial file exists"
        DownloadManager.ERROR_DEVICE_NOT_FOUND -> "External storage unavailable"
        in 400..599 -> "HTTP $reason from model repository"
        else -> "Error code $reason"
    }

    data class DownloadNetworkConfig(
        val allowedNetworkTypes: Int,
        val allowedOverMetered: Boolean,
        val allowedOverRoaming: Boolean
    )

    fun computeDownloadNetworkConfig(
        allowMobileData: Boolean = true,
        allowMeteredWifi: Boolean = true
    ): DownloadNetworkConfig {
        val types = DownloadManager.Request.NETWORK_WIFI or
            if (allowMobileData) DownloadManager.Request.NETWORK_MOBILE else 0
        return DownloadNetworkConfig(
            allowedNetworkTypes = types,
            allowedOverMetered = allowMobileData || allowMeteredWifi,
            allowedOverRoaming = false
        )
    }

    fun download(c: Context, allowMeteredWifi: Boolean = true, allowMobileData: Boolean = true) {
        val app = c.applicationContext
        check(!verifying.get()) { "Model verification is already running" }
        val f = modelFile(app)
        f.parentFile?.mkdirs()
        val usable = f.parentFile?.usableSpace ?: 0L
        if (usable <= SIZE + 512 * 1024 * 1024L) {
            val err = "At least 3.1 GB free storage is required (available: ${usable / 1024 / 1024} MB)"
            prefs(app).edit().putString("last_error", err).apply()
            Log.e(TAG, err)
            throw IllegalStateException(err)
        }
        val dm = app.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val old = prefs(app).getLong("download_id", -1)
        if (old > 0) dm.remove(old)
        if (f.exists()) check(f.delete()) { "Could not replace incomplete model" }
        val netCfg = computeDownloadNetworkConfig(allowMobileData = allowMobileData, allowMeteredWifi = allowMeteredWifi)
        val request = DownloadManager.Request(Uri.parse(URL))
            .setTitle("StrictRoutines offline Gemma model")
            .setDescription("2.59 GB · Wi-Fi or Mobile Data · verified on-device")
            .setAllowedNetworkTypes(netCfg.allowedNetworkTypes)
            .setAllowedOverMetered(netCfg.allowedOverMetered)
            .setAllowedOverRoaming(netCfg.allowedOverRoaming)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationUri(Uri.fromFile(f))
        val id = dm.enqueue(request)
        Log.i(TAG, "Enqueued Gemma 4 E2B DownloadManager id=$id url=$URL allowMobileData=$allowMobileData allowMeteredWifi=$allowMeteredWifi")
        prefs(app).edit().putLong("download_id", id).remove("verified_sha").remove("last_error").apply()
    }
    fun verifyAsync(c: Context, callback: ((String) -> Unit)? = null) {
        if (!verifying.compareAndSet(false, true)) return
        val app = c.applicationContext
        executor.execute {
            val message = try {
                val f = modelFile(app)
                require(f.length() == SIZE) { "Incomplete model: size mismatch" }
                require(hash(f) == SHA256) { "Model checksum mismatch; retry download" }
                prefs(app).edit().putString("verified_sha", SHA256).putLong("verified_mtime", f.lastModified())
                    .remove("download_id").remove("last_error").apply()
                "Model verified · Test Model before relying on PC-off fallback"
            } catch (e: Exception) {
                val message = e.message ?: "Model verification failed"
                prefs(app).edit().remove("verified_sha").remove("download_id").putString("last_error", message).apply()
                message
            } finally { verifying.set(false) }
            callback?.invoke(message)
        }
    }
    fun importModel(c: Context, uri: Uri, callback: (String) -> Unit) {
        if (!verifying.compareAndSet(false, true)) { callback("A model operation is already running"); return }
        val app = c.applicationContext
        executor.execute {
            val target = modelFile(app)
            val temp = File(target.parentFile, "$FILE_NAME.importing")
            val message = try {
                target.parentFile?.mkdirs()
                require((target.parentFile?.usableSpace ?: 0) > SIZE + 512 * 1024 * 1024L) { "At least 3 GB free storage required" }
                app.contentResolver.openInputStream(uri).use { input ->
                    requireNotNull(input) { "Cannot open selected model" }
                    temp.outputStream().use { output ->
                        val buffer = ByteArray(1024 * 1024)
                        var total = 0L
                        while (true) {
                            val n = input.read(buffer); if (n < 0) break
                            total += n; require(total <= SIZE) { "Wrong model or desktop GGUF file selected" }
                            output.write(buffer, 0, n)
                        }
                    }
                }
                require(temp.length() == SIZE && hash(temp) == SHA256) { "Select the official Gemma 4 E2B .litertlm file" }
                val oldId = prefs(app).getLong("download_id", -1)
                if (oldId > 0) (app.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager).remove(oldId)
                if (target.exists()) require(target.delete()) { "Cannot replace installed model" }
                require(temp.renameTo(target)) { "Cannot save verified model" }
                prefs(app).edit().putString("verified_sha", SHA256).putLong("verified_mtime", target.lastModified())
                    .remove("download_id").remove("last_error").apply()
                "Model imported and verified"
            } catch (e: Exception) { e.message ?: "Model import failed" }
            finally { temp.delete(); verifying.set(false) }
            callback(message)
        }
    }
    private fun hash(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1024 * 1024)
            while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
