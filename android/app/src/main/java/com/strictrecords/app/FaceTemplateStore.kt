@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.ContentValues
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Restricted encrypted storage for ONE registered user's face template.
 * - Uses AndroidKeyStore AES-256-GCM at rest (`filesDir/biometrics/enrolled_face_template.enc`).
 * - Raw embeddings are never exposed to UI, chat responses, or plaintext logs.
 * - Automatic overwrite during ordinary verification is blocked; replacement or deletion
 *   requires explicit admin/recovery authorization.
 */
object FaceTemplateStore {

    private const val PREFS_NAME = "strictrecords_face_biometrics_v1"
    private const val KEYSTORE_ALIAS = "strictrecords_face_template_v1"
    private const val TEMPLATE_DIR = "biometrics"
    private const val TEMPLATE_FILE = "enrolled_face_template.enc"
    private const val GCM_TAG_BITS = 128
    private const val IV_LEN = 12

    interface TemplateCipher {
        fun encrypt(plaintext: ByteArray): ByteArray
        fun decrypt(ciphertext: ByteArray): ByteArray
    }

    private object AndroidKeyStoreCipher : TemplateCipher {
        private fun getOrCreateKey(): SecretKey {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            val existing = ks.getKey(KEYSTORE_ALIAS, null) as? SecretKey
            if (existing != null) return existing
            val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            val spec = KeyGenParameterSpec.Builder(
                KEYSTORE_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build()
            gen.init(spec)
            return gen.generateKey()
        }

        override fun encrypt(plaintext: ByteArray): ByteArray {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
            val iv = cipher.iv
            val enc = cipher.doFinal(plaintext)
            return ByteArray(1 + iv.size + enc.size).apply {
                this[0] = iv.size.toByte()
                System.arraycopy(iv, 0, this, 1, iv.size)
                System.arraycopy(enc, 0, this, 1 + iv.size, enc.size)
            }
        }

        override fun decrypt(ciphertext: ByteArray): ByteArray {
            require(ciphertext.size > 1 + IV_LEN) { "Corrupt encrypted template" }
            val ivLen = ciphertext[0].toInt() and 0xFF
            require(ivLen in 8..32 && ciphertext.size > 1 + ivLen) { "Invalid template IV" }
            val iv = ciphertext.copyOfRange(1, 1 + ivLen)
            val body = ciphertext.copyOfRange(1 + ivLen, ciphertext.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
            return cipher.doFinal(body)
        }
    }

    @Volatile
    private var overrideCipher: TemplateCipher? = null

    internal fun setCipherForTesting(cipher: TemplateCipher?) {
        overrideCipher = cipher
    }

    /** Utility for creating an ephemeral AES-256-GCM test cipher on JVM tests without AndroidKeyStore. */
    internal fun createJvmAesGcmCipherForTesting(): TemplateCipher {
        val keyBytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val key = SecretKeySpec(keyBytes, "AES")
        return object : TemplateCipher {
            override fun encrypt(plaintext: ByteArray): ByteArray {
                val iv = ByteArray(IV_LEN).also { SecureRandom().nextBytes(it) }
                val c = Cipher.getInstance("AES/GCM/NoPadding")
                c.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
                val enc = c.doFinal(plaintext)
                return ByteArray(1 + iv.size + enc.size).apply {
                    this[0] = iv.size.toByte()
                    System.arraycopy(iv, 0, this, 1, iv.size)
                    System.arraycopy(enc, 0, this, 1 + iv.size, enc.size)
                }
            }

            override fun decrypt(ciphertext: ByteArray): ByteArray {
                val ivLen = ciphertext[0].toInt() and 0xFF
                val iv = ciphertext.copyOfRange(1, 1 + ivLen)
                val body = ciphertext.copyOfRange(1 + ivLen, ciphertext.size)
                val c = Cipher.getInstance("AES/GCM/NoPadding")
                c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
                return c.doFinal(body)
            }
        }
    }

    data class EnrollmentStatus(
        val enrolled: Boolean,
        val templateId: String,
        val registeredAtIso: String,
        val modelName: String,
        val frameCount: Int,
        val encryptedAtRest: Boolean,
        val templateSha256Prefix: String,
        val backendConfirmed: Boolean = false
    )

    data class EnrollmentResult(
        val success: Boolean,
        val message: String,
        val templateId: String = "",
        val replacedExisting: Boolean = false,
        val syncedWithBackend: Boolean = false
    )

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun templateFile(context: Context): File =
        File(File(context.applicationContext.filesDir, TEMPLATE_DIR).apply { mkdirs() }, TEMPLATE_FILE)

    private fun pendingSyncRefFile(context: Context): File =
        File(File(context.applicationContext.filesDir, TEMPLATE_DIR).apply { mkdirs() }, "pending_sync_ref.jpg")

    private fun activeCipher(): TemplateCipher = overrideCipher ?: AndroidKeyStoreCipher

    fun currentUserId(context: Context): String {
        val app = context.applicationContext
        val db = StrictRecordsLocalDb.getInstance(app)
        val regAcc = db.getDeviceRegistration()?.optString("account_id", "")?.trim().orEmpty()
        if (regAcc.isNotBlank()) return regAcc
        return db.getConfigValue("account_id", "user_lok").trim().ifBlank { "user_lok" }
    }

    enum class EnrollmentState {
        NOT_ENROLLED,
        ENROLLMENT_PENDING,
        ENROLLED,
        SYNC_PENDING,
        REVOKED,
        ENROLLMENT_ERROR
    }

    fun isEnrolled(context: Context): Boolean {
        val file = templateFile(context)
        val tid = prefs(context).getString("template_id", "").orEmpty()
        return tid.isNotBlank() && file.isFile && file.length() > 32L
    }

    fun isEnrolledForUser(context: Context, expectedUserId: String = currentUserId(context)): Boolean {
        if (!isEnrolled(context)) return false
        val p = prefs(context)
        if (p.getBoolean("revoked", false)) return false
        val cleanExpected = expectedUserId.trim()
        val storedUser = p.getString("enrolled_user_id", "").orEmpty().trim()
        if (storedUser.isBlank()) {
            // Backfill legacy template enrolled before enrolled_user_id was persisted.
            if (cleanExpected.isNotBlank()) {
                p.edit().putString("enrolled_user_id", cleanExpected).apply()
            }
            return true
        }
        if (cleanExpected.isBlank() || storedUser.equals(cleanExpected, ignoreCase = true)) return true
        // Allow seamless match between local default account_id ("user_lok") and authenticated Firebase UID/account.
        if (storedUser.equals("user_lok", ignoreCase = true) || cleanExpected.equals("user_lok", ignoreCase = true)) {
            return true
        }
        val db = StrictRecordsLocalDb.getInstance(context.applicationContext)
        val knownIds = setOfNotNull(
            db.getDeviceRegistration()?.optString("account_id", "")?.trim()?.takeIf { it.isNotBlank() },
            db.getConfigValue("account_id", "").trim().takeIf { it.isNotBlank() },
            db.getConfigValue("firebase_uid", "").trim().takeIf { it.isNotBlank() },
            db.getConfigValue("student_email", "").trim().takeIf { it.isNotBlank() }
        )
        return knownIds.any { it.equals(storedUser, ignoreCase = true) }
    }

    fun resolveAuthoritativeState(context: Context, expectedUserId: String = currentUserId(context)): EnrollmentState {
        val p = prefs(context)
        if (p.getBoolean("revoked", false)) return EnrollmentState.REVOKED
        if (isEnrolledForUser(context, expectedUserId)) {
            return if (p.getBoolean("backend_confirmed", false)) {
                EnrollmentState.ENROLLED
            } else {
                EnrollmentState.SYNC_PENDING
            }
        }
        if (p.getBoolean("enrollment_pending", false)) return EnrollmentState.ENROLLMENT_PENDING
        return EnrollmentState.NOT_ENROLLED
    }

    fun getPublicStatus(context: Context): EnrollmentStatus {
        val p = prefs(context)
        val enrolled = isEnrolled(context)
        return EnrollmentStatus(
            enrolled = enrolled,
            templateId = if (enrolled) p.getString("template_id", "").orEmpty() else "",
            registeredAtIso = if (enrolled) p.getString("registered_at_iso", "").orEmpty() else "",
            modelName = if (enrolled) p.getString("model_name", FaceDescriptorRules.MODEL_NAME).orEmpty() else FaceDescriptorRules.MODEL_NAME,
            frameCount = if (enrolled) p.getInt("frame_count", 0) else 0,
            encryptedAtRest = enrolled,
            templateSha256Prefix = if (enrolled) p.getString("template_digest_prefix", "").orEmpty() else "",
            backendConfirmed = enrolled && p.getBoolean("backend_confirmed", false)
        )
    }

    data class PreparedEnrollment(
        val templateId: String,
        val frameCount: Int,
        val modelName: String,
        val digestHex: String,
        val encryptedAtRestBytes: ByteArray,
        val transitEnvelope: JSONObject,
        val userId: String = "user_lok"
    )

    @Synchronized
    fun prepareEnrollment(
        context: Context,
        frameEmbeddings: List<FloatArray>,
        adminReplaceAuthorized: Boolean = false
    ): Pair<PreparedEnrollment?, String?> {
        val app = context.applicationContext
        val userId = currentUserId(app)
        val alreadyEnrolled = isEnrolled(app)
        if (alreadyEnrolled && !adminReplaceAuthorized) {
            return null to "A face profile is already registered. Use Administrator Authorization to replace it."
        }
        if (frameEmbeddings.size < 3) {
            return null to "At least 3 consistent neutral frames are required for face registration."
        }
        val (consistent, _) = FaceDescriptorRules.isEnrollmentConsistent(frameEmbeddings)
        if (!consistent) {
            return null to "Captured frames were inconsistent. Keep only one steady face centered in clear lighting."
        }
        val centroid = FaceDescriptorRules.centroid(frameEmbeddings)
        val rawBytes = floatsToBytes(centroid)
        val encrypted = activeCipher().encrypt(rawBytes)
        val digestHex = sha256Hex(encrypted).take(32)
        val newTemplateId = "face_${UUID.randomUUID().toString().replace("-", "").take(16)}"
        val transit = encryptTransitEnvelope(
            JSONObject().apply {
                put("user_id", userId)
                put("template_id", newTemplateId)
                put("model_name", FaceDescriptorRules.MODEL_NAME)
                put("digest", digestHex)
                put("b64", Base64.encodeToString(encrypted, Base64.NO_WRAP))
            }.toString(),
            "strictrecords_face_$newTemplateId"
        )
        rawBytes.fill(0)
        return PreparedEnrollment(
            templateId = newTemplateId,
            frameCount = frameEmbeddings.size,
            modelName = FaceDescriptorRules.MODEL_NAME,
            digestHex = digestHex,
            encryptedAtRestBytes = encrypted,
            transitEnvelope = transit,
            userId = userId
        ) to null
    }

    @Synchronized
    fun commitPreparedTemplate(
        context: Context,
        prepared: PreparedEnrollment,
        actor: String = "user_lok",
        replaceReason: String = "",
        backendConfirmed: Boolean = false
    ): EnrollmentResult {
        val app = context.applicationContext
        val alreadyEnrolled = isEnrolled(app)
        val file = templateFile(app)
        val tmp = File(file.parentFile, "$TEMPLATE_FILE.tmp")
        tmp.writeBytes(prepared.encryptedAtRestBytes)
        if (!tmp.renameTo(file)) {
            file.writeBytes(prepared.encryptedAtRestBytes)
            tmp.delete()
        }
        val nowIso = StrictRecordsLocalDb.getInstance(app).nowIso()
        prefs(app).edit()
            .putString("template_id", prepared.templateId)
            .putString("enrolled_user_id", prepared.userId)
            .putString("registered_at_iso", nowIso)
            .putString("model_name", prepared.modelName)
            .putInt("frame_count", prepared.frameCount)
            .putString("template_digest_prefix", prepared.digestHex.take(16))
            .putBoolean("backend_confirmed", backendConfirmed)
            .apply()

        recordBiometricAudit(
            context = app,
            action = if (alreadyEnrolled) "FACE_TEMPLATE_REPLACED" else "FACE_TEMPLATE_REGISTERED",
            actor = actor,
            details = JSONObject().apply {
                put("user_id", prepared.userId)
                put("template_id", prepared.templateId)
                put("model_name", prepared.modelName)
                put("frame_count", prepared.frameCount)
                put("encrypted_digest_prefix", prepared.digestHex.take(16))
                put("backend_confirmed", backendConfirmed)
                if (replaceReason.isNotBlank()) put("reason", replaceReason)
            }
        )
        return EnrollmentResult(
            success = true,
            message = if (alreadyEnrolled) "Face registration replaced successfully." else "Face registration completed successfully.",
            templateId = prepared.templateId,
            replacedExisting = alreadyEnrolled
        )
    }

    /**
     * Commits a verified AES-256-GCM biometric template locally and records optional backend sync
     * state. Works cleanly offline without any backend server or internet; deferred sync uploads
     * the encrypted envelope later when paired/connected.
     */
    fun uploadAndConfirmRegistration(
        context: Context,
        prepared: PreparedEnrollment,
        referenceJpegBytes: ByteArray,
        actor: String = "user_lok",
        adminReplaceAuthorized: Boolean = false,
        adminPin: String = "",
        replaceReason: String = ""
    ): EnrollmentResult {
        val app = context.applicationContext
        if (referenceJpegBytes.size < 256) {
            return EnrollmentResult(
                success = false,
                message = "Reference face capture failed quality validation. Please retry."
            )
        }
        val db = StrictRecordsLocalDb.getInstance(app)
        val reg = db.getDeviceRegistration()
        val endpoint = reg?.optString("server_endpoint", "")?.trim()?.trimEnd('/').orEmpty()
        val devId = reg?.optString("device_id", db.getDeviceId()).orEmpty().ifBlank { db.getDeviceId() }
        val devToken = reg?.optString("device_token", "").orEmpty()

        val targetUserId = prepared.userId.ifBlank { currentUserId(app) }
        val payload = JSONObject().apply {
            put("user_id", targetUserId)
            put("account_id", targetUserId)
            put("template_id", prepared.templateId)
            put("model_name", prepared.modelName)
            put("frame_count", prepared.frameCount)
            put("embedding_digest_sha256", prepared.digestHex)
            put("encrypted_template_envelope", prepared.transitEnvelope)
            put("reference_image_base64", Base64.encodeToString(referenceJpegBytes, Base64.NO_WRAP))
            put("device_id", devId)
            put("actor", actor.ifBlank { targetUserId })
            put("admin_replace_authorized", adminReplaceAuthorized)
            if (adminPin.isNotBlank()) put("admin_pin", adminPin)
            if (replaceReason.isNotBlank()) put("replace_reason", replaceReason)
        }

        if (endpoint.isNotBlank()) {
            try {
                val url = java.net.URL("$endpoint/api/face/register")
                val conn = (url.openConnection() as java.net.HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 5_000
                    readTimeout = 8_000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                    setRequestProperty("X-Device-Id", devId)
                    if (devToken.isNotBlank()) setRequestProperty("Authorization", "Bearer $devToken")
                }
                conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                val txt = (if (code in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                conn.disconnect()
                val resp = runCatching { JSONObject(txt) }.getOrNull()
                if (code in 200..299 && resp != null && resp.optBoolean("success", false) &&
                    resp.optBoolean("registered", false) && resp.optString("status") == "REGISTERED"
                ) {
                    clearPendingSyncState(app)
                    val committed = commitPreparedTemplate(
                        context = app,
                        prepared = prepared,
                        actor = actor,
                        replaceReason = replaceReason,
                        backendConfirmed = true
                    )
                    return committed.copy(syncedWithBackend = true)
                }
                // Explicit policy/auth rejection from a reachable backend (4xx) must NOT commit locally.
                if (code in 400..499) {
                    val err = resp?.optString("error")?.ifBlank { null } ?: "Backend rejected face registration (HTTP $code)."
                    return EnrollmentResult(
                        success = false,
                        message = "$err Existing face profile was preserved."
                    )
                }
            } catch (_: Throwable) {
                // Backend server unreachable / offline — proceed with local encrypted enrollment + deferred sync queue.
            }
        }

        // Offline / no-backend enrollment: 4 frames already passed ML Kit single-face + calibration + centroid consistency.
        val committed = commitPreparedTemplate(
            context = app,
            prepared = prepared,
            actor = actor,
            replaceReason = replaceReason,
            backendConfirmed = false
        )
        if (!committed.success) return committed

        savePendingSyncState(
            context = app,
            prepared = prepared,
            referenceJpegBytes = referenceJpegBytes,
            actor = actor,
            adminReplaceAuthorized = adminReplaceAuthorized,
            replaceReason = replaceReason
        )
        return committed.copy(
            syncedWithBackend = false,
            message = "Face registered cleanly on-device (offline mode). Sync to server queued for when connected."
        )
    }

    private fun savePendingSyncState(
        context: Context,
        prepared: PreparedEnrollment,
        referenceJpegBytes: ByteArray,
        actor: String,
        adminReplaceAuthorized: Boolean,
        replaceReason: String
    ) {
        val app = context.applicationContext
        runCatching { pendingSyncRefFile(app).writeBytes(referenceJpegBytes) }
        prefs(app).edit()
            .putBoolean("pending_backend_sync", true)
            .putBoolean("pending_backend_delete", false)
            .putString("pending_sync_template_id", prepared.templateId)
            .putString("pending_sync_digest", prepared.digestHex)
            .putString("pending_sync_envelope", prepared.transitEnvelope.toString())
            .putString("pending_sync_actor", actor)
            .putBoolean("pending_sync_admin_replace", adminReplaceAuthorized)
            .putString("pending_sync_replace_reason", replaceReason)
            .apply()
    }

    private fun clearPendingSyncState(context: Context) {
        val app = context.applicationContext
        runCatching { pendingSyncRefFile(app).delete() }
        prefs(app).edit()
            .putBoolean("pending_backend_sync", false)
            .remove("pending_sync_template_id")
            .remove("pending_sync_digest")
            .remove("pending_sync_envelope")
            .remove("pending_sync_actor")
            .remove("pending_sync_admin_replace")
            .remove("pending_sync_replace_reason")
            .apply()
    }

    fun syncStatusWithBackend(context: Context): EnrollmentStatus {
        val app = context.applicationContext
        val db = StrictRecordsLocalDb.getInstance(app)
        val reg = db.getDeviceRegistration()
        val endpoint = reg?.optString("server_endpoint", "")?.trim()?.trimEnd('/').orEmpty()
        if (endpoint.isNotBlank()) {
            val devId = reg?.optString("device_id", db.getDeviceId()).orEmpty().ifBlank { db.getDeviceId() }
            val devToken = reg?.optString("device_token", "").orEmpty()
            val p = prefs(app)

            val activeUserId = prefs(app).getString("enrolled_user_id", "").orEmpty().ifBlank { currentUserId(app) }

            // 1. Push deferred offline deletion before querying status
            if (p.getBoolean("pending_backend_delete", false) && !isEnrolled(app)) {
                runCatching {
                    val conn = (java.net.URL("$endpoint/api/face/delete").openConnection() as java.net.HttpURLConnection).apply {
                        requestMethod = "POST"
                        connectTimeout = 5000
                        readTimeout = 6000
                        doOutput = true
                        setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                        setRequestProperty("X-Device-Id", devId)
                        if (devToken.isNotBlank()) setRequestProperty("Authorization", "Bearer $devToken")
                    }
                    conn.outputStream.use {
                        it.write(JSONObject().apply {
                            put("user_id", activeUserId)
                            put("account_id", activeUserId)
                            put("admin_authorized", true)
                            put("actor", p.getString("pending_delete_actor", "administrator"))
                            put("reason", p.getString("pending_delete_reason", "Offline admin reset"))
                        }.toString().toByteArray(Charsets.UTF_8))
                    }
                    if (conn.responseCode in 200..299) {
                        p.edit().putBoolean("pending_backend_delete", false).apply()
                    }
                    conn.disconnect()
                }
            }

            // 2. Push deferred offline registration before querying /api/face/status
            if (p.getBoolean("pending_backend_sync", false) && isEnrolled(app)) {
                val refFile = pendingSyncRefFile(app)
                val envStr = p.getString("pending_sync_envelope", "").orEmpty()
                if (refFile.isFile && refFile.length() > 256 && envStr.isNotBlank()) {
                    runCatching {
                        val payload = JSONObject().apply {
                            put("user_id", activeUserId)
                            put("account_id", activeUserId)
                            put("template_id", p.getString("pending_sync_template_id", p.getString("template_id", "")))
                            put("model_name", p.getString("model_name", FaceDescriptorRules.MODEL_NAME))
                            put("frame_count", p.getInt("frame_count", 4))
                            put("embedding_digest_sha256", p.getString("pending_sync_digest", ""))
                            put("encrypted_template_envelope", JSONObject(envStr))
                            put("reference_image_base64", Base64.encodeToString(refFile.readBytes(), Base64.NO_WRAP))
                            put("device_id", devId)
                            put("actor", p.getString("pending_sync_actor", "user_lok"))
                            put("admin_replace_authorized", p.getBoolean("pending_sync_admin_replace", false))
                            val rr = p.getString("pending_sync_replace_reason", "").orEmpty()
                            if (rr.isNotBlank()) put("replace_reason", rr)
                        }
                        val conn = (java.net.URL("$endpoint/api/face/register").openConnection() as java.net.HttpURLConnection).apply {
                            requestMethod = "POST"
                            connectTimeout = 6000
                            readTimeout = 10_000
                            doOutput = true
                            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                            setRequestProperty("X-Device-Id", devId)
                            if (devToken.isNotBlank()) setRequestProperty("Authorization", "Bearer $devToken")
                        }
                        conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
                        val code = conn.responseCode
                        conn.disconnect()
                        if (code in 200..299) {
                            p.edit().putBoolean("backend_confirmed", true).apply()
                            clearPendingSyncState(app)
                        }
                    }
                }
            }

            runCatching {
                val encodedUid = java.net.URLEncoder.encode(activeUserId, "UTF-8")
                val conn = (java.net.URL("$endpoint/api/face/status?account_id=$encodedUid").openConnection() as java.net.HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 5000
                    readTimeout = 5000
                    setRequestProperty("X-Device-Id", devId)
                    if (devToken.isNotBlank()) setRequestProperty("Authorization", "Bearer $devToken")
                }
                if (conn.responseCode in 200..299) {
                    val json = JSONObject(conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() })
                    if (json.has("registered")) {
                        val remoteRegistered = json.optBoolean("registered", false)
                        if (!remoteRegistered && prefs(app).getBoolean("backend_confirmed", false)) {
                            // Cleared on backend by admin -> remove stale local cache
                            runCatching { templateFile(app).delete() }
                            prefs(app).edit().clear().apply()
                        } else if (remoteRegistered) {
                            prefs(app).edit().putBoolean("backend_confirmed", true).apply()
                        }
                    }
                }
                conn.disconnect()
            }
        }
        return getPublicStatus(app)
    }

    fun deleteOnBackendAndLocal(
        context: Context,
        adminPin: String,
        actor: String = "administrator",
        reason: String = "Account biometric reset"
    ): Pair<Boolean, String> {
        val app = context.applicationContext
        val db = StrictRecordsLocalDb.getInstance(app)
        val reg = db.getDeviceRegistration()
        val endpoint = reg?.optString("server_endpoint", "")?.trim()?.trimEnd('/').orEmpty()
        var syncedDelete = false
        if (endpoint.isNotBlank()) {
            val devId = reg?.optString("device_id", db.getDeviceId()).orEmpty().ifBlank { db.getDeviceId() }
            val devToken = reg?.optString("device_token", "").orEmpty()
            var authRejectedMsg: String? = null
            runCatching {
                val conn = (java.net.URL("$endpoint/api/face/delete").openConnection() as java.net.HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 5000
                    readTimeout = 6000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                    setRequestProperty("X-Device-Id", devId)
                    if (devToken.isNotBlank()) setRequestProperty("Authorization", "Bearer $devToken")
                }
                conn.outputStream.use {
                    val activeUserId = prefs(app).getString("enrolled_user_id", "").orEmpty().ifBlank { currentUserId(app) }
                    it.write(JSONObject().apply {
                        put("user_id", activeUserId)
                        put("account_id", activeUserId)
                        put("admin_pin", adminPin)
                        put("admin_authorized", true)
                        put("actor", actor)
                        put("reason", reason)
                    }.toString().toByteArray(Charsets.UTF_8))
                }
                val rc = conn.responseCode
                val errBody = (if (rc in 200..299) null else conn.errorStream)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                conn.disconnect()
                if (rc in 200..299) {
                    syncedDelete = true
                } else if (rc in 400..499) {
                    authRejectedMsg = runCatching { JSONObject(errBody).optString("error") }.getOrNull()
                        ?.ifBlank { null } ?: "Backend rejected administrator deletion (HTTP $rc)."
                }
            }
            if (authRejectedMsg != null) {
                return false to authRejectedMsg!!
            }
        }
        clearPendingSyncState(app)
        deleteTemplateAuthorized(app, adminAuthorized = true, actor = actor, reason = reason)
        if (!syncedDelete && endpoint.isNotBlank()) {
            prefs(app).edit()
                .putBoolean("pending_backend_delete", true)
                .putString("pending_delete_actor", actor)
                .putString("pending_delete_reason", reason)
                .apply()
        }
        return true to if (syncedDelete || endpoint.isBlank()) {
            "Registered face template deleted."
        } else {
            "Registered face template deleted on-device (offline — backend sync queued)."
        }
    }

    @Synchronized
    fun enrollTemplate(
        context: Context,
        frameEmbeddings: List<FloatArray>,
        actor: String = "user_lok",
        adminReplaceAuthorized: Boolean = false,
        replaceReason: String = ""
    ): EnrollmentResult {
        val (prepared, err) = prepareEnrollment(context, frameEmbeddings, adminReplaceAuthorized)
        if (prepared == null) {
            return EnrollmentResult(success = false, message = err ?: "Enrollment preparation failed.")
        }
        return commitPreparedTemplate(
            context = context,
            prepared = prepared,
            actor = actor,
            replaceReason = replaceReason,
            backendConfirmed = false
        )
    }

    @Synchronized
    fun deleteTemplateAuthorized(
        context: Context,
        adminAuthorized: Boolean,
        actor: String = "administrator",
        reason: String = "Account biometric reset"
    ): Boolean {
        if (!adminAuthorized) return false
        val app = context.applicationContext
        val oldId = prefs(app).getString("template_id", "").orEmpty()
        runCatching { templateFile(app).delete() }
        prefs(app).edit().clear().apply()
        recordBiometricAudit(
            context = app,
            action = "FACE_TEMPLATE_DELETED",
            actor = actor,
            details = JSONObject().apply {
                put("previous_template_id", oldId)
                put("reason", reason)
            }
        )
        return true
    }

    internal data class SingleFrameMatchResult(
        val enrolled: Boolean,
        val matched: Boolean,
        val reasonCode: String,
        val userMessage: String
    )

    /** Fast single-frame match for live continuous identity verification; decrypts briefly and zeroes buffer. */
    @Synchronized
    internal fun verifySingleFrameForUser(
        context: Context,
        probeEmbedding: FloatArray,
        expectedUserId: String = currentUserId(context)
    ): SingleFrameMatchResult {
        val app = context.applicationContext
        val file = templateFile(app)
        if (!isEnrolled(app)) {
            return SingleFrameMatchResult(
                enrolled = false,
                matched = false,
                reasonCode = "FACE_NOT_REGISTERED",
                userMessage = "No registered face profile found. Register your face before wake-up verification."
            )
        }
        val storedUser = prefs(app).getString("enrolled_user_id", "").orEmpty()
        if (storedUser.isNotBlank() && storedUser != expectedUserId) {
            return SingleFrameMatchResult(
                enrolled = false,
                matched = false,
                reasonCode = "TEMPLATE_USER_MISMATCH",
                userMessage = "Registered face profile does not match the signed-in account."
            )
        }
        val plainBytes = try {
            activeCipher().decrypt(file.readBytes())
        } catch (_: Throwable) {
            return SingleFrameMatchResult(
                enrolled = false,
                matched = false,
                reasonCode = "TEMPLATE_DECRYPT_ERROR",
                userMessage = "Enrolled face template unavailable. Re-register via Admin Security."
            )
        }
        val enrolled = bytesToFloats(plainBytes)
        plainBytes.fill(0)
        val (matched, _, _) = FaceDescriptorRules.matchesTemplate(enrolled, listOf(probeEmbedding))
        enrolled.fill(0f)
        return if (matched) {
            SingleFrameMatchResult(
                enrolled = true,
                matched = true,
                reasonCode = "FACE_IDENTITY_MATCHED",
                userMessage = "Registered user identity matched."
            )
        } else {
            SingleFrameMatchResult(
                enrolled = true,
                matched = false,
                reasonCode = "FACE_MISMATCH",
                userMessage = "Face does not match the registered user profile."
            )
        }
    }

    /** Package-internal verification; decrypts enrolled template in memory and wipes buffer afterward. */
    @Synchronized
    internal fun verifyProbe(
        context: Context,
        probeEmbeddings: List<FloatArray>,
        expectedUserId: String = currentUserId(context)
    ): FaceBiometricEngine.VerificationResult {
        val app = context.applicationContext
        val file = templateFile(app)
        if (!isEnrolled(app)) {
            recordVerificationAudit(app, passed = false, reasonCode = "FACE_NOT_REGISTERED")
            return FaceBiometricEngine.VerificationResult(
                verdict = PresentationAttackRules.SpoofVerdict.NEEDS_RETRY,
                matched = false,
                reasonCode = "FACE_NOT_REGISTERED",
                userMessage = "Face registration is required before verification.",
                flags = listOf("NOT_ENROLLED"),
                diagnosticStage = FaceBiometricEngine.VerificationDiagnosticStage.CAMERA_READY,
                retryInstruction = "Register your face profile before running verification."
            )
        }
        val storedUser = prefs(app).getString("enrolled_user_id", "").orEmpty()
        if (storedUser.isNotBlank() && storedUser != expectedUserId) {
            recordVerificationAudit(app, passed = false, reasonCode = "TEMPLATE_USER_MISMATCH")
            return FaceBiometricEngine.VerificationResult(
                verdict = PresentationAttackRules.SpoofVerdict.REJECTED,
                matched = false,
                reasonCode = "TEMPLATE_USER_MISMATCH",
                userMessage = "Enrolled face template belongs to a different StrictRecords user.",
                flags = listOf("USER_MISMATCH"),
                diagnosticStage = FaceBiometricEngine.VerificationDiagnosticStage.IDENTITY_MISMATCH,
                retryInstruction = "Switch to the registered user account or reset face template via Admin."
            )
        }
        val plainBytes = try {
            activeCipher().decrypt(file.readBytes())
        } catch (_: Throwable) {
            recordVerificationAudit(app, passed = false, reasonCode = "TEMPLATE_DECRYPT_ERROR")
            return FaceBiometricEngine.VerificationResult(
                verdict = PresentationAttackRules.SpoofVerdict.NEEDS_REVIEW,
                matched = false,
                reasonCode = "TEMPLATE_DECRYPT_ERROR",
                userMessage = "Enrolled face template could not be read. Re-register via Admin Security.",
                flags = listOf("DECRYPT_FAILED"),
                diagnosticStage = FaceBiometricEngine.VerificationDiagnosticStage.CAMERA_READY,
                retryInstruction = "Re-register your face template in Settings -> Biometric Security."
            )
        }

        val enrolled = bytesToFloats(plainBytes)
        plainBytes.fill(0)

        val (matched, _, _) = FaceDescriptorRules.matchesTemplate(enrolled, probeEmbeddings)
        enrolled.fill(0f)

        return if (matched) {
            recordVerificationAudit(app, passed = true, reasonCode = "FACE_IDENTITY_MATCHED")
            FaceBiometricEngine.VerificationResult(
                verdict = PresentationAttackRules.SpoofVerdict.APPROVED,
                matched = true,
                reasonCode = "FACE_IDENTITY_MATCHED",
                userMessage = "Face identity verified against registered profile.",
                flags = emptyList(),
                diagnosticStage = FaceBiometricEngine.VerificationDiagnosticStage.IDENTITY_MATCHED
            )
        } else {
            recordVerificationAudit(app, passed = false, reasonCode = "FACE_MISMATCH")
            FaceBiometricEngine.VerificationResult(
                verdict = PresentationAttackRules.SpoofVerdict.REJECTED,
                matched = false,
                reasonCode = "FACE_MISMATCH",
                userMessage = "Face does not match the registered profile.",
                flags = listOf("IDENTITY_MISMATCH"),
                diagnosticStage = FaceBiometricEngine.VerificationDiagnosticStage.IDENTITY_MISMATCH,
                retryInstruction = "Face the camera straight ahead in even lighting. Only the registered user can verify."
            )
        }
    }

    /** Encrypts sensitive biometric audit payload for transit using AES-256-GCM. */
    fun encryptTransitEnvelope(plaintextJson: String, sessionSecret: String): JSONObject {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest((sessionSecret.ifBlank { "strictrecords-biometric-transit" }).toByteArray(Charsets.UTF_8))
        val key = SecretKeySpec(digest, "AES")
        val iv = ByteArray(IV_LEN).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        val ct = cipher.doFinal(plaintextJson.toByteArray(Charsets.UTF_8))
        return JSONObject().apply {
            put("alg", "AES-256-GCM")
            put("iv_b64", Base64.encodeToString(iv, Base64.NO_WRAP))
            put("ciphertext_b64", Base64.encodeToString(ct, Base64.NO_WRAP))
        }
    }

    internal fun recordVerificationAudit(context: Context, passed: Boolean, reasonCode: String) {
        recordBiometricAudit(
            context = context,
            action = if (passed) "FACE_VERIFY_PASSED" else "FACE_VERIFY_REJECTED",
            actor = "wakeup_verification",
            details = JSONObject().apply {
                put("user_id", currentUserId(context))
                put("template_id", prefs(context).getString("template_id", ""))
                put("reason_code", reasonCode)
                put("passed", passed)
            }
        )
    }

    private fun recordBiometricAudit(context: Context, action: String, actor: String, details: JSONObject) {
        runCatching {
            val db = StrictRecordsLocalDb.getInstance(context.applicationContext)
            val nowIso = db.nowIso()
            val auditId = "bio_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}"
            db.writableDatabase.insert(
                "admin_audit_logs",
                null,
                ContentValues().apply {
                    put("audit_id", auditId)
                    put("admin_user", actor)
                    put("action_type", action)
                    put("field_changed", "biometric_face_template")
                    put("old_value", "")
                    put("new_value", details.toString())
                    put("timestamp", nowIso)
                    put("device_id", db.getDeviceId())
                }
            )
            db.enqueueSyncEvent(
                "BIOMETRIC_FACE_AUDIT",
                JSONObject().apply {
                    put("audit_id", auditId)
                    put("action_type", action)
                    put("actor", actor)
                    put("details", details)
                    put("timestamp", nowIso)
                },
                context.applicationContext
            )
        }
    }

    private fun floatsToBytes(vec: FloatArray): ByteArray {
        val bb = ByteBuffer.allocate(vec.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (f in vec) bb.putFloat(f)
        return bb.array()
    }

    private fun bytesToFloats(bytes: ByteArray): FloatArray {
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val n = bytes.size / 4
        return FloatArray(n) { bb.getFloat() }
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
