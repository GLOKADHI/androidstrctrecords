@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import android.util.Base64
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.Socket
import java.net.URI
import java.security.SecureRandom
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Lightweight Supabase Realtime WebSocket client (Phoenix v2 protocol over RFC 6455 TLS).
 *
 * Battery rule (Phase 5):
 * - Connected ONLY while the app UI is foregrounded OR an active Strict Session is running.
 * - Immediately disconnected when idle in the background.
 * - Triggers incremental delta pulls via `SupabaseSyncEngine` instead of full-database reloads.
 */
object SupabaseRealtimeClient {
    private const val TAG = "SupabaseRealtime"
    private val foregroundActive = AtomicBoolean(false)
    private val strictSessionActive = AtomicBoolean(false)
    private val running = AtomicBoolean(false)
    private val refCounter = AtomicInteger(1)
    private val scheduler = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "Supabase-Realtime-Heartbeat").apply { isDaemon = true }
    }

    @Volatile private var workerThread: Thread? = null
    @Volatile private var activeSocket: Socket? = null
    @Volatile private var heartbeatFuture: ScheduledFuture<*>? = null
    @Volatile private var appContext: Context? = null

    fun setForegroundActive(context: Context, active: Boolean) {
        appContext = context.applicationContext
        foregroundActive.set(active)
        reconcileConnectionState(context)
    }

    fun setStrictSessionActive(context: Context, active: Boolean) {
        appContext = context.applicationContext
        strictSessionActive.set(active)
        reconcileConnectionState(context)
    }

    fun shouldStayConnected(context: Context): Boolean {
        if (!SupabaseConfig.isCloudSyncEnabled(context)) return false
        if (!SupabaseAuthManager.isSignedIn(context)) return false
        if (!HardwareDeviceVerifier.isNetworkOrWifiAvailable(context)) return false
        return foregroundActive.get() || strictSessionActive.get()
    }

    @Synchronized
    fun reconcileConnectionState(context: Context) {
        appContext = context.applicationContext
        if (shouldStayConnected(context)) {
            startIfNeeded(context)
        } else {
            disconnect("idle_background_or_unauthenticated")
        }
    }

    @Synchronized
    private fun startIfNeeded(context: Context) {
        if (running.get()) return
        val wsUrl = SupabaseConfig.realtimeWebSocketUrl(context) ?: return
        running.set(true)
        workerThread = Thread({
            var failures = 0
            while (running.get() && shouldStayConnected(context)) {
                try {
                    val token = SupabaseAuthManager.ensureValidAccessToken(context)
                    if (token.isNullOrBlank()) {
                        Thread.sleep(10_000L)
                        continue
                    }
                    connectAndListen(context, wsUrl, token)
                    failures = 0
                } catch (e: InterruptedException) {
                    break
                } catch (e: Exception) {
                    if (running.get()) {
                        Log.d(TAG, "Realtime reconnect scheduled: ${e.message}")
                    }
                } finally {
                    closeActiveSocket()
                }
                if (!running.get() || !shouldStayConnected(context)) break
                failures = (failures + 1).coerceAtMost(6)
                val backoffMs = (2_000L shl (failures - 1)).coerceAtMost(60_000L)
                try {
                    Thread.sleep(backoffMs)
                } catch (_: InterruptedException) {
                    break
                }
            }
            running.set(false)
        }, "Supabase-Realtime-WS").apply {
            isDaemon = true
            start()
        }
    }

    @Synchronized
    fun disconnect(reason: String = "manual") {
        if (!running.getAndSet(false) && activeSocket == null) return
        Log.d(TAG, "Disconnecting Supabase Realtime ($reason)")
        heartbeatFuture?.cancel(true)
        heartbeatFuture = null
        closeActiveSocket()
        workerThread?.interrupt()
        workerThread = null
    }

    private fun closeActiveSocket() {
        runCatching { activeSocket?.close() }
        activeSocket = null
    }

    private fun connectAndListen(context: Context, wsUrl: String, accessToken: String) {
        val uri = URI(wsUrl)
        val host = uri.host ?: error("Missing WebSocket host")
        val port = if (uri.port > 0) uri.port else 443
        val path = buildString {
            append(uri.rawPath?.ifBlank { "/" } ?: "/")
            if (!uri.rawQuery.isNullOrBlank()) append("?").append(uri.rawQuery)
        }

        val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
        val socket = (factory.createSocket(host, port) as SSLSocket).apply {
            soTimeout = 65_000
            startHandshake()
        }
        activeSocket = socket

        val nonce = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val wsKey = Base64.encodeToString(nonce, Base64.NO_WRAP)
        val out = socket.getOutputStream()
        val input = BufferedInputStream(socket.getInputStream())

        val handshake = buildString {
            append("GET ").append(path).append(" HTTP/1.1\r\n")
            append("Host: ").append(host).append("\r\n")
            append("Upgrade: websocket\r\n")
            append("Connection: Upgrade\r\n")
            append("Sec-WebSocket-Key: ").append(wsKey).append("\r\n")
            append("Sec-WebSocket-Version: 13\r\n\r\n")
        }
        out.write(handshake.toByteArray(Charsets.UTF_8))
        out.flush()

        val statusLine = readHttpLine(input) ?: error("Empty WebSocket handshake response")
        check(statusLine.contains("101")) { "WebSocket upgrade failed: $statusLine" }
        while (true) {
            val header = readHttpLine(input) ?: error("Unexpected EOF during handshake")
            if (header.isEmpty()) break
        }

        val userId = SupabaseAuthManager.currentUserId(context)
        val changes = JSONArray()
        listOf(
            "user_settings",
            "schedules",
            "strict_sessions",
            "points_transactions",
            "rewards",
            "evidence",
            "device_status"
        ).forEach { table ->
            changes.put(
                JSONObject()
                    .put("event", "*")
                    .put("schema", "public")
                    .put("table", table)
                    .put("filter", "user_id=eq.$userId")
            )
        }

        val joinMsg = JSONObject()
            .put("topic", "realtime:public")
            .put("event", "phx_join")
            .put("ref", refCounter.getAndIncrement().toString())
            .put(
                "payload",
                JSONObject()
                    .put("config", JSONObject().put("postgres_changes", changes))
                    .put("access_token", accessToken)
            )
        sendTextFrame(out, joinMsg.toString())

        heartbeatFuture?.cancel(true)
        heartbeatFuture = scheduler.scheduleWithFixedDelay({
            try {
                if (activeSocket != null && running.get()) {
                    val hb = JSONObject()
                        .put("topic", "phoenix")
                        .put("event", "heartbeat")
                        .put("payload", JSONObject())
                        .put("ref", refCounter.getAndIncrement().toString())
                    sendTextFrame(out, hb.toString())
                }
            } catch (_: Exception) {
                closeActiveSocket()
            }
        }, 25, 25, TimeUnit.SECONDS)

        // Read frames until closed or backgrounded
        while (running.get() && shouldStayConnected(context)) {
            val frame = readFrame(input) ?: break
            when (frame.opcode) {
                0x1 -> handleRealtimeMessage(context, String(frame.payload, Charsets.UTF_8))
                0x8 -> break // Close frame
                0x9 -> sendFrame(out, 0xA, frame.payload) // Pong
            }
        }
        heartbeatFuture?.cancel(true)
        heartbeatFuture = null
    }

    private fun handleRealtimeMessage(context: Context, text: String) {
        val msg = runCatching { JSONObject(text) }.getOrNull() ?: return
        val event = msg.optString("event")
        if (event == "postgres_changes") {
            val table = msg.optJSONObject("payload")?.optJSONObject("data")?.optString("table").orEmpty()
            Log.d(TAG, "Realtime change notification on table=$table -> scheduling incremental delta pull")
            SupabaseSyncEngine.triggerDebouncedSync(context, "realtime:$table", delayMs = 750L)
        }
    }

    private class WsFrame(val opcode: Int, val payload: ByteArray)

    private fun readHttpLine(input: BufferedInputStream): String? {
        val buf = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0) return if (buf.size() == 0) null else buf.toString("UTF-8")
            if (b == '\n'.code) {
                val bytes = buf.toByteArray()
                val len = if (bytes.isNotEmpty() && bytes[bytes.size - 1] == '\r'.code.toByte()) bytes.size - 1 else bytes.size
                return String(bytes, 0, len, Charsets.UTF_8)
            }
            buf.write(b)
        }
    }

    private fun readFrame(input: BufferedInputStream): WsFrame? {
        val b0 = input.read()
        if (b0 < 0) return null
        val b1 = input.read()
        if (b1 < 0) return null
        val opcode = b0 and 0x0F
        val masked = (b1 and 0x80) != 0
        var length = (b1 and 0x7F).toLong()
        if (length == 126L) {
            val hi = input.read()
            val lo = input.read()
            if (hi < 0 || lo < 0) return null
            length = ((hi shl 8) or lo).toLong()
        } else if (length == 127L) {
            var v = 0L
            for (i in 0 until 8) {
                val ch = input.read()
                if (ch < 0) return null
                v = (v shl 8) or ch.toLong()
            }
            length = v
        }
        val mask = if (masked) ByteArray(4).also { readFully(input, it) } else null
        if (length < 0 || length > 2_000_000L) return null
        val payload = ByteArray(length.toInt())
        readFully(input, payload)
        if (mask != null) {
            for (i in payload.indices) {
                payload[i] = (payload[i].toInt() xor mask[i % 4].toInt()).toByte()
            }
        }
        return WsFrame(opcode, payload)
    }

    private fun readFully(input: BufferedInputStream, dest: ByteArray) {
        var offset = 0
        while (offset < dest.size) {
            val n = input.read(dest, offset, dest.size - offset)
            if (n < 0) error("EOF while reading WebSocket frame")
            offset += n
        }
    }

    @Synchronized
    private fun sendTextFrame(out: OutputStream, text: String) {
        sendFrame(out, 0x1, text.toByteArray(Charsets.UTF_8))
    }

    @Synchronized
    private fun sendFrame(out: OutputStream, opcode: Int, payload: ByteArray) {
        val header = ByteArrayOutputStream()
        header.write(0x80 or (opcode and 0x0F))
        val len = payload.size
        when {
            len <= 125 -> header.write(0x80 or len)
            len <= 65535 -> {
                header.write(0x80 or 126)
                header.write((len ushr 8) and 0xFF)
                header.write(len and 0xFF)
            }
            else -> {
                header.write(0x80 or 127)
                val l = len.toLong()
                for (shift in 56 downTo 0 step 8) {
                    header.write(((l ushr shift) and 0xFFL).toInt())
                }
            }
        }
        val mask = ByteArray(4).also { SecureRandom().nextBytes(it) }
        header.write(mask)
        val masked = ByteArray(payload.size)
        for (i in payload.indices) {
            masked[i] = (payload[i].toInt() xor mask[i % 4].toInt()).toByte()
        }
        out.write(header.toByteArray())
        out.write(masked)
        out.flush()
    }
}
