@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.Application
import android.content.ComponentCallbacks2

/**
 * Application entry point for StrictRecords.
 *
 * Performs strictly lightweight Stage 1 shell setup in [onCreate] (zero SQLite opens,
 * zero ML/CameraX init, zero network calls) and forwards OS memory pressure callbacks
 * to [ResourceAwareTaskCoordinator] so every cache owner can evict proportionally.
 */
class StrictRecordsApplication : Application(), ComponentCallbacks2 {

    override fun onCreate() {
        super.onCreate()
        StartupStageCoordinator.markStage1Started(this)
        ResourceAwareTaskCoordinator.initialize(this)
        AppForegroundTracker.ensureRegistered(this)
        EverydayTropicalTheme.ensureInitialized(this, db = null)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        ResourceAwareTaskCoordinator.onTrimMemory(level)
    }

    override fun onLowMemory() {
        super.onLowMemory()
        ResourceAwareTaskCoordinator.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
    }
}
