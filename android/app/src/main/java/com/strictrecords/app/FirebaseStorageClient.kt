@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import android.net.Uri
import com.google.android.gms.tasks.Tasks
import com.google.firebase.storage.FirebaseStorage
import com.google.firebase.storage.StorageException
import com.google.firebase.storage.StorageMetadata
import com.google.firebase.storage.UploadTask
import java.io.File
import java.net.ConnectException
import java.net.UnknownHostException
import java.util.concurrent.TimeoutException
import java.util.concurrent.TimeUnit

/**
 * Firebase Cloud Storage client for binary evidence uploads (`evidence/...`).
 */
object FirebaseStorageClient {

    data class UploadResult(
        val success: Boolean,
        val storagePath: String = "",
        val downloadUrl: String = "",
        val error: String = ""
    )

    fun buildEvidencePath(workspaceOrUserId: String, date: String, submissionId: String, fileName: String): String {
        val ext = fileName.substringAfterLast('.', "jpg").lowercase().ifBlank { "jpg" }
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
        if (!localFile.exists() || localFile.length() <= 0L) {
            return UploadResult(false, error = ImageUploadTelemetry.MSG_MISSING_LOCAL_FILE)
        }
        val app = FirebaseConfig.getOrInitFirebaseApp(context)
            ?: return UploadResult(false, error = "Firebase Storage not configured")
        if (!FirebaseAuthManager.isSignedIn(context)) {
            return UploadResult(false, error = "AUTH_ERROR: Firebase sign-in required — please sign in to upload evidence.")
        }
        val owner = FirebaseAuthManager.currentUserId(context).ifBlank { FirebaseConfig.getWorkspaceId(context) }
        val objectPath = buildEvidencePath(owner, date, submissionId, localFile.name)

        var uploadTask: UploadTask? = null
        return try {
            val storage = FirebaseStorage.getInstance(app)
            val ref = storage.reference.child(objectPath)
            val meta = StorageMetadata.Builder()
                .setContentType(mimeType.ifBlank { "image/jpeg" })
                .build()
            val task = ref.putFile(Uri.fromFile(localFile), meta)
            uploadTask = task
            task.addOnProgressListener { snapshot ->
                val total = snapshot.totalByteCount.coerceAtLeast(0L)
                val sent = snapshot.bytesTransferred.coerceIn(0L, total.takeIf { it > 0L } ?: Long.MAX_VALUE)
                onProgress?.invoke(sent, total)
            }
            Tasks.await(task, timeoutSeconds.coerceAtLeast(1L), TimeUnit.SECONDS)
            val dlUrl = runCatching {
                Tasks.await(ref.downloadUrl, 10, TimeUnit.SECONDS).toString()
            }.getOrDefault("")
            UploadResult(success = true, storagePath = objectPath, downloadUrl = dlUrl)
        } catch (e: Exception) {
            // Tasks.await timing out does not cancel the Firebase task. Cancel it so a retry
            // cannot leave two uploads racing to write the same idempotent object path.
            uploadTask?.let { task ->
                if (!task.isComplete) task.cancel()
            }
            val cause = e.cause
            val storageEx = (e as? StorageException) ?: (cause as? StorageException)
            val msg = cause?.message ?: e.message ?: "Firebase Storage upload failed"
            val readable = when {
                storageEx != null && (
                    storageEx.errorCode == StorageException.ERROR_NOT_AUTHENTICATED ||
                        storageEx.errorCode == StorageException.ERROR_NOT_AUTHORIZED ||
                        storageEx.httpResultCode == 401 ||
                        storageEx.httpResultCode == 403
                    ) -> "AUTH_ERROR: Storage authentication failed (${storageEx.message ?: "HTTP ${storageEx.httpResultCode}"})"
                e is TimeoutException || cause is TimeoutException ||
                    e is UnknownHostException || cause is UnknownHostException ||
                    e is ConnectException || cause is ConnectException ->
                    "SERVER_UNREACHABLE: ${ImageUploadTelemetry.MSG_SERVER_UNREACHABLE}"
                else -> msg
            }
            UploadResult(false, error = readable)
        }
    }
}
