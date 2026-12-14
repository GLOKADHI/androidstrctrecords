@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import android.util.Log
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.MetadataChanges
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Battery-aware Cloud Firestore realtime listener manager.
 *
 * - Attaches live `addSnapshotListener` subscriptions ONLY when the app UI is foregrounded
 *   or an active Strict Session is running.
 * - Immediately detaches listeners when idle/backgrounded.
 * - Triggers debounced incremental delta pulls via [FirebaseFirestoreSyncEngine].
 */
object FirebaseRealtimeSyncClient {
    private const val TAG = "FirebaseRealtime"
    private val foregroundActive = AtomicBoolean(false)
    private val strictSessionActive = AtomicBoolean(false)
    private val activeRegistrations = mutableListOf<ListenerRegistration>()
    private var lastTriggerMs = 0L

    fun setForegroundActive(context: Context, active: Boolean) {
        foregroundActive.set(active)
        reconcileConnectionState(context)
    }

    fun setStrictSessionActive(context: Context, active: Boolean) {
        strictSessionActive.set(active)
        reconcileConnectionState(context)
    }

    fun shouldStayConnected(context: Context): Boolean {
        if (!FirebaseConfig.isCloudSyncEnabled(context)) return false
        if (!FirebaseAuthManager.isSignedIn(context)) return false
        if (!HardwareDeviceVerifier.isNetworkOrWifiAvailable(context)) return false
        return foregroundActive.get() || strictSessionActive.get()
    }

    @Synchronized
    fun reconcileConnectionState(context: Context) {
        val app = context.applicationContext
        if (shouldStayConnected(app)) {
            startIfNeeded(app)
        } else {
            disconnect("idle_background_or_unauthenticated")
        }
    }

    @Synchronized
    private fun startIfNeeded(context: Context) {
        if (activeRegistrations.isNotEmpty()) return
        val firestore = FirebaseConfig.getFirestore(context) ?: return
        val workspaceId = FirebaseConfig.getWorkspaceId(context)
        val root = FirebaseFirestoreSyncEngine.workspaceRoot(firestore, workspaceId)

        val watchedCollections = listOf(
            "strict_sessions",
            "family_mode",
            "schedules",
            "points_transactions",
            "user_settings",
            "evidence"
        )

        Log.d(TAG, "Attaching Firestore snapshot listeners for workspace=$workspaceId")
        for (col in watchedCollections) {
            val reg = root.collection(col).addSnapshotListener(MetadataChanges.EXCLUDE) { snapshots, error ->
                if (error != null) {
                    Log.w(TAG, "Firestore listener warning ($col): ${error.message}")
                    return@addSnapshotListener
                }
                if (snapshots == null || snapshots.metadata.hasPendingWrites()) return@addSnapshotListener
                if (snapshots.documentChanges.isEmpty()) return@addSnapshotListener

                val now = System.currentTimeMillis()
                if (now - lastTriggerMs >= 400L) {
                    lastTriggerMs = now
                    FirebaseFirestoreSyncEngine.triggerDebouncedSync(
                        context,
                        reason = "firestore_snapshot:$col",
                        delayMs = 450L
                    )
                }
            }
            activeRegistrations.add(reg)
        }
    }

    @Synchronized
    fun disconnect(reason: String = "manual") {
        if (activeRegistrations.isEmpty()) return
        Log.d(TAG, "Detaching Firestore snapshot listeners ($reason)")
        for (reg in activeRegistrations) {
            runCatching { reg.remove() }
        }
        activeRegistrations.clear()
    }
}
