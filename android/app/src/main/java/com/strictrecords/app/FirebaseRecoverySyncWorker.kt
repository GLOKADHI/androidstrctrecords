@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * WorkManager-based background synchronization & 15-minute recovery worker for Cloud Firestore.
 */
class FirebaseRecoverySyncWorker(context: Context, params: WorkerParameters) :
    CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        ResourceAwareTaskCoordinator.initialize(applicationContext)
        if (!FirebaseConfig.isCloudSyncEnabled(applicationContext) ||
            !FirebaseAuthManager.isSignedIn(applicationContext)
        ) {
            return@withContext Result.success()
        }
        if (!ResourceAwareTaskCoordinator.canRunHeavyMlOrBackgroundWork()) {
            ResourceAwareTaskCoordinator.enqueueUnique(
                taskKey = "firebase_recovery_deferred",
                priority = ResourceAwareTaskCoordinator.TaskPriority.P2_ESSENTIAL_DEFERRED,
                persistTag = "firebase_sync"
            ) {
                enqueueImmediateWhenConnected(applicationContext)
            }
            return@withContext Result.retry()
        }
        val ok = FirebaseFirestoreSyncEngine.syncNowBlocking(applicationContext, reason = "workmanager_recovery")
        if (ok) Result.success() else Result.retry()
    }

    companion object {
        private const val PERIODIC_WORK_NAME = "firebase-periodic-recovery-sync"
        private const val IMMEDIATE_WORK_NAME = "firebase-outbox-flush"

        fun schedulePeriodicRecovery(context: Context) {
            val app = context.applicationContext
            if (!FirebaseConfig.isCloudSyncEnabled(app)) return
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val req = PeriodicWorkRequestBuilder<FirebaseRecoverySyncWorker>(15, TimeUnit.MINUTES)
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(app).enqueueUniquePeriodicWork(
                PERIODIC_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                req
            )
        }

        fun enqueueImmediateWhenConnected(context: Context) {
            val app = context.applicationContext
            if (!FirebaseConfig.isCloudSyncEnabled(app)) return
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val req = OneTimeWorkRequestBuilder<FirebaseRecoverySyncWorker>()
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(app).enqueueUniqueWork(
                IMMEDIATE_WORK_NAME,
                ExistingWorkPolicy.KEEP,
                req
            )
        }
    }
}
