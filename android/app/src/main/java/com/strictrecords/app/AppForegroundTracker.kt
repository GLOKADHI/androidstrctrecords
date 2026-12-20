@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import java.lang.ref.WeakReference
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Tracks foreground/background state of the StrictRecords app process without
 * relying on background Activity launches or intrusive system overlays.
 */
object AppForegroundTracker {

    fun interface ForegroundListener {
        fun onAppResumed(activity: Activity)
    }

    private val registered = AtomicBoolean(false)
    private val startedCount = AtomicInteger(0)
    private val resumedCount = AtomicInteger(0)
    private val listeners = CopyOnWriteArraySet<ForegroundListener>()

    @Volatile
    private var resumedActivityRef: WeakReference<Activity?> = WeakReference(null)

    @Volatile
    private var testingOverrideForeground: Boolean? = null

    private val callbacks = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}

        override fun onActivityStarted(activity: Activity) {
            val prev = startedCount.getAndIncrement()
            if (prev == 0) {
                ResourceAwareTaskCoordinator.onAppForegroundChanged(true)
            }
        }

        override fun onActivityResumed(activity: Activity) {
            resumedCount.incrementAndGet()
            resumedActivityRef = WeakReference(activity)
            ResourceAwareTaskCoordinator.onAppForegroundChanged(true)
            listeners.forEach { runCatching { it.onAppResumed(activity) } }
        }

        override fun onActivityPaused(activity: Activity) {
            resumedCount.updateAndGet { cur -> (cur - 1).coerceAtLeast(0) }
            if (resumedActivityRef.get() === activity) {
                resumedActivityRef = WeakReference(null)
            }
        }

        override fun onActivityStopped(activity: Activity) {
            val remaining = startedCount.updateAndGet { cur -> (cur - 1).coerceAtLeast(0) }
            if (remaining == 0 && resumedCount.get() == 0) {
                ResourceAwareTaskCoordinator.onAppForegroundChanged(false)
            }
        }

        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}

        override fun onActivityDestroyed(activity: Activity) {
            if (resumedActivityRef.get() === activity) {
                resumedActivityRef = WeakReference(null)
            }
        }
    }

    fun ensureRegistered(context: Context) {
        val app = context.applicationContext as? Application ?: return
        if (registered.compareAndSet(false, true)) {
            app.registerActivityLifecycleCallbacks(callbacks)
            ResourceAwareTaskCoordinator.initialize(app)
        }
    }

    fun addForegroundListener(listener: ForegroundListener) {
        listeners.add(listener)
    }

    fun removeForegroundListener(listener: ForegroundListener) {
        listeners.remove(listener)
    }

    fun isAppInForeground(context: Context? = null): Boolean {
        testingOverrideForeground?.let { return it }
        context?.let { ensureRegistered(it) }
        val activeActivity = currentForegroundActivity()
        if (activeActivity != null) return true
        if (resumedCount.get() > 0 || startedCount.get() > 0) return true
        val appCtx = context?.applicationContext ?: return false
        return runCatching {
            val am = appCtx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return@runCatching false
            val pkg = appCtx.packageName
            am.runningAppProcesses.orEmpty().any { proc ->
                proc.processName == pkg &&
                    proc.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
            }
        }.getOrDefault(false)
    }

    fun currentForegroundActivity(): Activity? {
        val act = resumedActivityRef.get() ?: return null
        return if (!act.isFinishing && !act.isDestroyed) act else null
    }

    internal fun setForegroundStateForTesting(inForeground: Boolean?, activity: Activity? = null) {
        testingOverrideForeground = inForeground
        resumedActivityRef = WeakReference(activity)
        if (inForeground == true) {
            startedCount.set(1)
            resumedCount.set(if (activity != null) 1 else 0)
            ResourceAwareTaskCoordinator.onAppForegroundChanged(true)
        } else if (inForeground == false) {
            startedCount.set(0)
            resumedCount.set(0)
            ResourceAwareTaskCoordinator.onAppForegroundChanged(false)
        }
    }

    internal fun resetForTesting() {
        testingOverrideForeground = null
        startedCount.set(0)
        resumedCount.set(0)
        resumedActivityRef = WeakReference(null)
        listeners.clear()
    }
}

/**
 * Zero-overhead process initialization provider that registers [AppForegroundTracker]
 * automatically before any Activity or BroadcastReceiver runs.
 */
class AppForegroundTrackerInitProvider : ContentProvider() {
    override fun onCreate(): Boolean {
        context?.let { AppForegroundTracker.ensureRegistered(it) }
        return true
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?
    ): Int = 0
}
