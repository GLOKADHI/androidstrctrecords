package com.strictrecords.app

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File

/** Debug-only PendingIntent destination. No DB, scheduler, proof, score, or sync access. */
class ReminderNavigationProbeActivity : Activity() {
    companion object {
        const val EXTRA_NONCE = "REMINDER_PROBE_NONCE"
        private val writeLock = Any()
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        recordDelivery(intent, "onCreate")
        finish()
    }

    override fun onNewIntent(next: Intent?) {
        super.onNewIntent(next)
        if (next != null) {
            setIntent(next)
            recordDelivery(next, "onNewIntent")
        }
        finish()
    }

    private fun recordDelivery(source: Intent, lifecycle: String) {
        val nonce = source.getStringExtra(EXTRA_NONCE).orEmpty()
        if (!Regex("[A-Za-z0-9-]{1,80}").matches(nonce)) return
        synchronized(writeLock) {
            val directory = File(cacheDir, "reminder-host-regression").apply { mkdirs() }
            val record = AtomicFile(File(directory, "probe-$nonce.json"))
            val previous = runCatching {
                record.openRead().bufferedReader().use { JSONObject(it.readText()) }
            }.getOrNull()
            val result = JSONObject()
                .put("nonce", nonce)
                .put("deliveries", (previous?.optInt("deliveries", 0) ?: 0) + 1)
                .put("last_lifecycle", lifecycle)
                .put("last_elapsed_ms", SystemClock.elapsedRealtime())
                .put("database_access", false)
                .put("scheduler_changes", false)
                .put("proof_or_ledger_writes", false)
            val stream = record.startWrite()
            try {
                stream.write(result.toString(2).toByteArray(Charsets.UTF_8))
                record.finishWrite(stream)
            } catch (error: Throwable) {
                record.failWrite(stream)
                throw error
            }
        }
    }
}
