@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import android.net.Uri
import com.google.android.gms.tasks.Tasks
import com.google.firebase.FirebaseException
import com.google.firebase.storage.FirebaseStorage
import com.google.firebase.storage.StorageException
import com.google.firebase.storage.StorageMetadata
import com.google.firebase.storage.UploadTask
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Firebase Cloud Storage client for binary evidence uploads (`evidence/...`)
 * with real `UploadTask` byte callbacks, 20s stall watchdog, and exact error taxonomy.
 */
object FirebaseStorageClient {

    private const val BUCKET_CIRCUIT_PREFS = "strictrecords_storage_circuit_v1"
    private const val BUCKET_CIRCUIT_TTL_MS = 6L * 60L * 60L * 1000L // 6 hours
    private val bucketUnavailableCache = ConcurrentHashMap<String, Long>()

    private val watchdogExecutor = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "StrictRecords-StorageWatchdog").apply { isDaemon = true }
    }

    private fun bucketCircuitKey(context: Context): String {
        val pid = runCatching { FirebaseConfig.getProjectId(context) }.getOrDefault("").trim()
        val bucket = runCatching { FirebaseConfig.getStorageBucket(context) }.getOrDefault("").trim()
        return if (pid.isBlank() && bucket.isBlank()) "" else "$pid|$bucket"
    }

    fun isStorageBucketCircuitOpen(
        context: Context,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        val key = bucketCircuitKey(context)
        if (key.isBlank()) return false
        var openedAt = bucketUnavailableCache[key] ?: 0L
        if (openedAt <= 0L) {
            openedAt = runCatching {
                context.applicationContext
                    .getSharedPreferences(BUCKET_CIRCUIT_PREFS, Context.MODE_PRIVATE)
                    .getLong(key, 0L)
            }.getOrDefault(0L)
            if (openedAt > 0L) {
                bucketUnavailableCache[key] = openedAt
            }
        }
        if (openedAt <= 0L) return false
        val age = nowMs - openedAt
        if (age in 0L until BUCKET_CIRCUIT_TTL_MS) {
            return true
        }
        bucketUnavailableCache.remove(key)
        runCatching {
            context.applicationContext
                .getSharedPreferences(BUCKET_CIRCUIT_PREFS, Context.MODE_PRIVATE)
                .edit()
                .remove(key)
                .apply()
        }
        return false
    }

    fun markStorageBucketUnavailable(
        context: Context,
        reason: String = "",
        nowMs: Long = System.currentTimeMillis()
    ) {
        val key = bucketCircuitKey(context)
        if (key.isBlank()) return
        bucketUnavailableCache[key] = nowMs
        runCatching {
            context.applicationContext
                .getSharedPreferences(BUCKET_CIRCUIT_PREFS, Context.MODE_PRIVATE)
                .edit()
                .putLong(key, nowMs)
                .putString("${key}_reason", reason.take(180))
                .apply()
        }
    }

    fun resetStorageBucketCircuitBreaker(context: Context? = null) {
        bucketUnavailableCache.clear()
        if (context != null) {
            runCatching {
                context.applicationContext
                    .getSharedPreferences(BUCKET_CIRCUIT_PREFS, Context.MODE_PRIVATE)
                    .edit()
                    .clear()
                    .apply()
            }
        }
    }

    data class UploadResult(
        val success: Boolean,
        val storagePath: String = "",
        val downloadUrl: String = "",
        val error: String = "",
        val failureKind: UploadFailureKind = UploadFailureKind.NONE,
        val bytesTransferred: Long = 0L,
        val totalBytes: Long = 0L,
        val md5Hash: String = "",
        val sizeBytes: Long = 0L
    )

    data class ObjectMetadataResult(
        val exists: Boolean,
        val sizeBytes: Long = 0L,
        val md5Hash: String = "",
        val failureKind: UploadFailureKind = UploadFailureKind.NONE,
        val error: String = ""
    )

    fun buildEvidencePath(workspaceOrUserId: String, date: String, submissionId: String, fileName: String): String {
        val ext = fileName.substringAfterLast('.', "jpg").lowercase(Locale.US).ifBlank { "jpg" }
        val cleanOwner = workspaceOrUserId.trim().replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "user_lok" }
        val cleanDate = date.replace(Regex("[^0-9-]"), "").ifBlank { "undated" }
        val cleanSub = submissionId.replace(Regex("[^A-Za-z0-9_-]"), "_")
        return "evidence/$cleanOwner/$cleanDate/$cleanSub.$ext"
    }

    fun uploadEvidenceFile(
        context: Context,
        localFile: File,
        date: String,
        submissionId: String,
        mimeType: String,
        onProgress: ((bytesTransferred: Long, totalBytes: Long) -> Unit)? = null,
        timeoutSeconds: Long = 45L
    ): UploadResult {
        if (!localFile.exists()) {
            return UploadResult(
                success = false,
                error = ImageUploadTelemetry.MSG_MISSING_LOCAL_FILE,
                failureKind = UploadFailureKind.MISSING_LOCAL_FILE
            )
        }
        val fileLen = localFile.length()
        if (fileLen <= 0L) {
            return UploadResult(
                success = false,
                error = "INVALID_EVIDENCE: ${ImageUploadTelemetry.MSG_INVALID_EVIDENCE}",
                failureKind = UploadFailureKind.INVALID_EVIDENCE
            )
        }
        val headBytes = runCatching {
            localFile.inputStream().use { input ->
                val buf = ByteArray(16)
                val read = input.read(buf)
                if (read > 0) buf.copyOf(read) else ByteArray(0)
            }
        }.getOrDefault(ByteArray(0))
        if (!FirestoreInlineEvidenceCodec.isValidImageHeader(headBytes) ||
            !FirestoreInlineEvidenceCodec.isSupportedMimeType(mimeType)
        ) {
            return UploadResult(
                success = false,
                error = "INVALID_EVIDENCE: ${ImageUploadTelemetry.MSG_INVALID_EVIDENCE}",
                failureKind = UploadFailureKind.INVALID_EVIDENCE
            )
        }

        val bucket = FirebaseConfig.getStorageBucket(context)
        val app = FirebaseConfig.getOrInitFirebaseApp(context)
        if (app == null || bucket.isBlank() || isStorageBucketCircuitOpen(context)) {
            return UploadResult(
                success = false,
                error = "STORAGE_BUCKET_UNAVAILABLE: ${ImageUploadTelemetry.MSG_STORAGE_BUCKET_UNAVAILABLE}",
                failureKind = UploadFailureKind.STORAGE_BUCKET_UNAVAILABLE
            )
        }

        if (!HardwareDeviceVerifier.isNetworkOrWifiAvailable(context)) {
            return UploadResult(
                success = false,
                error = "NETWORK_UNAVAILABLE: ${ImageUploadTelemetry.MSG_NETWORK_UNAVAILABLE}",
                failureKind = UploadFailureKind.NETWORK_UNAVAILABLE
            )
        }

        if (!FirebaseAuthManager.isSignedIn(context)) {
            return UploadResult(
                success = false,
                error = "AUTH_ERROR: ${ImageUploadTelemetry.MSG_AUTH_FALLBACK}",
                failureKind = UploadFailureKind.AUTH_ERROR
            )
        }
        val token = FirebaseAuthManager.ensureValidIdToken(context, forceRefresh = false)
            ?: FirebaseAuthManager.ensureValidIdToken(context, forceRefresh = true)
        if (token.isNullOrBlank()) {
            return UploadResult(
                success = false,
                error = "AUTH_ERROR: ${ImageUploadTelemetry.MSG_AUTH_FALLBACK}",
                failureKind = UploadFailureKind.AUTH_ERROR
            )
        }

        val owner = FirebaseAuthManager.currentUserId(context).ifBlank { FirebaseConfig.getWorkspaceId(context) }
        val objectPath = buildEvidencePath(owner, date, submissionId, localFile.name)

        var uploadTask: UploadTask? = null
        var watchdogFuture: ScheduledFuture<*>? = null
        val stalledOut = AtomicBoolean(false)
        val lastProgressAtMs = AtomicLong(System.currentTimeMillis())
        val lastTransferred = AtomicLong(0L)

        return try {
            val storage = FirebaseStorage.getInstance(app)
            val ref = storage.reference.child(objectPath)
            val meta = StorageMetadata.Builder()
                .setContentType(mimeType.ifBlank { "image/jpeg" })
                .build()
            val task = ref.putFile(Uri.fromFile(localFile), meta)
            uploadTask = task
            task.addOnProgressListener { snapshot ->
                val total = snapshot.totalByteCount.coerceAtLeast(fileLen)
                val sent = snapshot.bytesTransferred.coerceIn(0L, total)
                if (sent > lastTransferred.get()) {
                    lastTransferred.set(sent)
                    lastProgressAtMs.set(System.currentTimeMillis())
                }
                onProgress?.invoke(sent, total)
            }
            watchdogFuture = watchdogExecutor.scheduleAtFixedRate({
                val elapsed = System.currentTimeMillis() - lastProgressAtMs.get()
                if (!task.isComplete && elapsed >= ImageUploadTelemetry.STALL_THRESHOLD_MS) {
                    stalledOut.set(true)
                    runCatching { task.cancel() }
                }
            }, 2L, 2L, TimeUnit.SECONDS)

            val taskSnap = Tasks.await(task, timeoutSeconds.coerceAtLeast(1L), TimeUnit.SECONDS)
            watchdogFuture.cancel(false)
            val dlUrl = runCatching {
                Tasks.await(ref.downloadUrl, 10, TimeUnit.SECONDS).toString()
            }.getOrDefault("")
            val md5 = taskSnap?.metadata?.md5Hash.orEmpty()
            val size = taskSnap?.metadata?.sizeBytes ?: fileLen
            UploadResult(
                success = true,
                storagePath = objectPath,
                downloadUrl = dlUrl,
                failureKind = UploadFailureKind.NONE,
                bytesTransferred = fileLen,
                totalBytes = fileLen,
                md5Hash = md5,
                sizeBytes = size
            )
        } catch (e: Exception) {
            watchdogFuture?.cancel(false)
            uploadTask?.let { task ->
                if (!task.isComplete) runCatching { task.cancel() }
            }
            if (stalledOut.get()) {
                return UploadResult(
                    success = false,
                    error = "BACKEND_TIMEOUT: ${ImageUploadTelemetry.MSG_BACKEND_TIMEOUT}",
                    failureKind = UploadFailureKind.BACKEND_TIMEOUT,
                    bytesTransferred = lastTransferred.get(),
                    totalBytes = fileLen
                )
            }
            val cause = e.cause
            val storageEx = (e as? StorageException) ?: (cause as? StorageException)
            val msg = cause?.message ?: e.message ?: "Firebase Storage upload failed"
            val lower = msg.lowercase(Locale.US)
            val (kind, readable) = classifyStorageException(storageEx, e, cause, lower, msg)
            if (kind == UploadFailureKind.STORAGE_BUCKET_UNAVAILABLE) {
                markStorageBucketUnavailable(context, readable)
            }
            UploadResult(
                success = false,
                error = readable,
                failureKind = kind,
                bytesTransferred = lastTransferred.get(),
                totalBytes = fileLen
            )
        }
    }

    fun fetchObjectMetadata(
        context: Context,
        storagePath: String,
        timeoutSeconds: Long = 12L
    ): ObjectMetadataResult {
        if (storagePath.isBlank()) {
            return ObjectMetadataResult(exists = false, failureKind = UploadFailureKind.INVALID_EVIDENCE, error = "Blank storage path")
        }
        val app = FirebaseConfig.getOrInitFirebaseApp(context)
            ?: return ObjectMetadataResult(exists = false, failureKind = UploadFailureKind.STORAGE_BUCKET_UNAVAILABLE, error = ImageUploadTelemetry.MSG_STORAGE_BUCKET_UNAVAILABLE)
        return try {
            val storage = FirebaseStorage.getInstance(app)
            val meta = Tasks.await(storage.reference.child(storagePath).metadata, timeoutSeconds.coerceAtLeast(1L), TimeUnit.SECONDS)
            ObjectMetadataResult(
                exists = true,
                sizeBytes = meta.sizeBytes,
                md5Hash = meta.md5Hash.orEmpty(),
                failureKind = UploadFailureKind.NONE
            )
        } catch (e: Exception) {
            val cause = e.cause
            val storageEx = (e as? StorageException) ?: (cause as? StorageException)
            val msg = cause?.message ?: e.message ?: "Storage metadata check failed"
            val (kind, readable) = classifyStorageException(storageEx, e, cause, msg.lowercase(Locale.US), msg, isMetadataCheck = true)
            ObjectMetadataResult(exists = false, failureKind = kind, error = readable)
        }
    }

    private fun classifyStorageException(
        storageEx: StorageException?,
        e: Exception,
        cause: Throwable?,
        lower: String,
        msg: String,
        isMetadataCheck: Boolean = false
    ): Pair<UploadFailureKind, String> {
        val isObjectNotFound = isMetadataCheck && storageEx != null && (
            storageEx.errorCode == StorageException.ERROR_OBJECT_NOT_FOUND ||
                (storageEx.httpResultCode == 404 && !lower.contains("bucket"))
            )
        return when {
            isObjectNotFound -> {
                UploadFailureKind.TRANSFER_ERROR to msg
            }
            storageEx != null && (
                storageEx.errorCode == StorageException.ERROR_BUCKET_NOT_FOUND ||
                    storageEx.errorCode == StorageException.ERROR_PROJECT_NOT_FOUND ||
                    (!isMetadataCheck && (storageEx.httpResultCode == 404 || storageEx.errorCode == StorageException.ERROR_OBJECT_NOT_FOUND)) ||
                    lower.contains("object does not exist") ||
                    lower.contains("bucket") ||
                    lower.contains("not provisioned") ||
                    lower.contains("spark")
                ) -> {
                UploadFailureKind.STORAGE_BUCKET_UNAVAILABLE to
                    "STORAGE_BUCKET_UNAVAILABLE: ${ImageUploadTelemetry.MSG_STORAGE_BUCKET_UNAVAILABLE}"
            }
            storageEx != null && (
                storageEx.errorCode == StorageException.ERROR_NOT_AUTHENTICATED ||
                    storageEx.errorCode == StorageException.ERROR_NOT_AUTHORIZED ||
                    storageEx.httpResultCode == 401 ||
                    storageEx.httpResultCode == 403
                ) -> {
                UploadFailureKind.AUTH_ERROR to
                    "AUTH_ERROR: ${ImageUploadTelemetry.MSG_AUTH_FALLBACK}"
            }
            e is TimeoutException || cause is TimeoutException ||
                e is SocketTimeoutException || cause is SocketTimeoutException -> {
                UploadFailureKind.BACKEND_TIMEOUT to
                    "BACKEND_TIMEOUT: ${ImageUploadTelemetry.MSG_BACKEND_TIMEOUT}"
            }
            e is UnknownHostException || cause is UnknownHostException ||
                e is ConnectException || cause is ConnectException ||
                e is NoRouteToHostException || cause is NoRouteToHostException -> {
                UploadFailureKind.SERVER_UNREACHABLE to
                    "SERVER_UNREACHABLE: ${ImageUploadTelemetry.MSG_SERVER_UNREACHABLE}"
            }
            (e is FirebaseException || cause is FirebaseException || e is IOException || cause is IOException) &&
                (lower.contains("bucket") || lower.contains("404") || lower.contains("storage not configured")) -> {
                UploadFailureKind.STORAGE_BUCKET_UNAVAILABLE to
                    "STORAGE_BUCKET_UNAVAILABLE: ${ImageUploadTelemetry.MSG_STORAGE_BUCKET_UNAVAILABLE}"
            }
            else -> {
                UploadFailureKind.TRANSFER_ERROR to msg
            }
        }
    }
}
