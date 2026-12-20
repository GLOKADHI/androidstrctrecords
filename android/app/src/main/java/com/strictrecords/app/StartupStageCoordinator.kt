@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.MessageQueue
import android.os.SystemClock
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * 4-stage progressive initialization coordinator.
 *
 * - [Stage.STAGE_1_SHELL]: Pre-interactive Application/Activity shell only (< 50 ms main thread;
 *   zero SQLite open, zero ML/CameraX init, zero network I/O).
 * - [Stage.STAGE_2_VISIBLE_DATA]: Visible active destination data hydration & first frame render.
 * - [Stage.STAGE_3_DEFERRED_FEATURES]: Deferred on-demand or post-idle subsystems
 *   (>= 1500 ms post-first-frame + main-thread idle).
 * - [Stage.STAGE_4_BACKGROUND_SYNC]: Coalesced background sync, reconciliation, and health checks.
 */
object StartupStageCoordinator {

    enum class Stage {
        STAGE_1_SHELL,
        STAGE_2_VISIBLE_DATA,
        STAGE_3_DEFERRED_FEATURES,
        STAGE_4_BACKGROUND_SYNC
    }

    private const val STAGE_3_MIN_DELAY_MS = 1_500L
    private const val STAGE_3_IDLE_FALLBACK_MAX_DELAY_MS = 3_000L
    private const val STAGE_4_POST_STAGE3_DELAY_MS = 350L

    private val currentStageRef = AtomicReference(Stage.STAGE_1_SHELL)
    private val stage1StartedAtMs = AtomicLong(0L)
    private val firstFrameRendered = AtomicBoolean(false)
    private val firstFrameAtMs = AtomicLong(0L)
    private val stage3ScheduleInitiated = AtomicBoolean(false)

    private val scheduledStage3Keys = ConcurrentHashMap.newKeySet<String>()
    private val pendingStage3Tasks = ConcurrentHashMap<String, () -> Unit>()

    private val scheduledStage4Keys = ConcurrentHashMap.newKeySet<String>()
    private val pendingStage4Tasks = ConcurrentHashMap<String, () -> Unit>()

    private val initializedFeatures = ConcurrentHashMap.newKeySet<String>()
    private val featureLocks = ConcurrentHashMap<String, Any>()

    fun currentStage(): Stage = currentStageRef.get()

    fun isStageAtLeast(stage: Stage): Boolean =
        currentStageRef.get().ordinal >= stage.ordinal

    fun markStage1Started(context: Context) {
        val appCtx = context.applicationContext ?: context
        stage1StartedAtMs.compareAndSet(0L, safeUptimeMs())
        runCatching { ResourceAwareTaskCoordinator.initialize(appCtx) }
    }

    fun markStage2VisibleDataStarted() {
        advanceStageAtLeast(Stage.STAGE_2_VISIBLE_DATA)
    }

    /**
     * Marks that the first interactive UI frame has been rendered.
     * Schedules Stage 3 after main-thread idle and >= 1500 ms post-first-frame, then
     * advances to Stage 4 deferred sync via [ResourceAwareTaskCoordinator] at P2/P3
     * without blocking the main thread.
     */
    fun markFirstInteractiveFrameRendered(context: Context) {
        val appCtx = context.applicationContext ?: context
        runCatching { ResourceAwareTaskCoordinator.initialize(appCtx) }
        advanceStageAtLeast(Stage.STAGE_2_VISIBLE_DATA)

        if (!firstFrameRendered.compareAndSet(false, true)) {
            return
        }
        firstFrameAtMs.set(safeUptimeMs())

        if (!stage3ScheduleInitiated.compareAndSet(false, true)) {
            return
        }

        val mainLooper = runCatching { Looper.getMainLooper() }.getOrNull()
        if (mainLooper == null) {
            promoteToStage3AndDrain()
            promoteToStage4AndDrain()
            return
        }

        val mainHandler = Handler(mainLooper)
        val minDelayElapsed = AtomicBoolean(false)
        val idleObserved = AtomicBoolean(false)
        val stage3Promoted = AtomicBoolean(false)

        fun tryPromoteStage3() {
            if (minDelayElapsed.get() && idleObserved.get() && stage3Promoted.compareAndSet(false, true)) {
                promoteToStage3AndDrain()
                mainHandler.postDelayed({
                    promoteToStage4AndDrain()
                }, STAGE_4_POST_STAGE3_DELAY_MS)
            }
        }

        mainHandler.postDelayed({
            minDelayElapsed.set(true)
            tryPromoteStage3()
        }, STAGE_3_MIN_DELAY_MS)

        // Safety ceiling so Stage 3/4 never starve if continuous animations delay IdleHandler
        mainHandler.postDelayed({
            idleObserved.set(true)
            tryPromoteStage3()
        }, STAGE_3_IDLE_FALLBACK_MAX_DELAY_MS)

        val attachIdleHandler = Runnable {
            val queue = runCatching { Looper.myQueue() }.getOrNull()
            if (queue != null) {
                queue.addIdleHandler(MessageQueue.IdleHandler {
                    idleObserved.set(true)
                    tryPromoteStage3()
                    false
                })
            } else {
                idleObserved.set(true)
                tryPromoteStage3()
            }
        }
        if (Looper.myLooper() == mainLooper) {
            attachIdleHandler.run()
        } else {
            mainHandler.post(attachIdleHandler)
        }
    }

    /**
     * Schedules a deduplicated Stage 3 deferred feature initialization/task.
     * Runs immediately via [ResourceAwareTaskCoordinator] (P2_ESSENTIAL_DEFERRED) if Stage 3
     * has already been reached, or queues until Stage 3/idle.
     */
    fun scheduleStage3(taskKey: String, block: () -> Unit) {
        val cleanKey = taskKey.trim()
        if (cleanKey.isEmpty()) return
        if (!scheduledStage3Keys.add(cleanKey)) return

        if (isStageAtLeast(Stage.STAGE_3_DEFERRED_FEATURES)) {
            dispatchStage3(cleanKey, block)
        } else {
            pendingStage3Tasks[cleanKey] = block
            if (isStageAtLeast(Stage.STAGE_3_DEFERRED_FEATURES)) {
                pendingStage3Tasks.remove(cleanKey)?.let { dispatchStage3(cleanKey, it) }
            }
        }
    }

    /**
     * Schedules a deduplicated Stage 4 background synchronization task via
     * [ResourceAwareTaskCoordinator] at [ResourceAwareTaskCoordinator.TaskPriority.P3_DEFERRABLE]
     * after Stage 3 / first-frame settle.
     */
    fun scheduleStage4(taskKey: String, block: () -> Unit) {
        scheduleStage4(taskKey, ResourceAwareTaskCoordinator.TaskPriority.P3_DEFERRABLE, block)
    }

    fun scheduleStage4(
        taskKey: String,
        priority: ResourceAwareTaskCoordinator.TaskPriority,
        block: () -> Unit
    ) {
        val cleanKey = taskKey.trim()
        if (cleanKey.isEmpty()) return
        if (!scheduledStage4Keys.add(cleanKey)) return

        val effectivePriority = when (priority) {
            ResourceAwareTaskCoordinator.TaskPriority.P0_CRITICAL,
            ResourceAwareTaskCoordinator.TaskPriority.P1_INTERACTIVE,
            ResourceAwareTaskCoordinator.TaskPriority.P2_ESSENTIAL_DEFERRED ->
                ResourceAwareTaskCoordinator.TaskPriority.P2_ESSENTIAL_DEFERRED
            ResourceAwareTaskCoordinator.TaskPriority.P3_DEFERRABLE ->
                ResourceAwareTaskCoordinator.TaskPriority.P3_DEFERRABLE
        }

        if (isStageAtLeast(Stage.STAGE_4_BACKGROUND_SYNC)) {
            dispatchStage4(cleanKey, effectivePriority, block)
        } else {
            pendingStage4Tasks[cleanKey] = {
                dispatchStage4(cleanKey, effectivePriority, block)
            }
            if (isStageAtLeast(Stage.STAGE_4_BACKGROUND_SYNC)) {
                pendingStage4Tasks.remove(cleanKey)?.invoke()
            }
        }
    }

    /**
     * Idempotent lazy-initialization guard so on-demand subsystems (CameraX, Wake-Up,
     * Food scanner, Marketplace, ML Kit) initialize once on entry without duplicate instances.
     */
    fun ensureFeatureInitialized(featureKey: String, initBlock: () -> Unit) {
        val cleanKey = featureKey.trim()
        if (cleanKey.isEmpty()) return
        if (initializedFeatures.contains(cleanKey)) return

        val lock = featureLocks.computeIfAbsent(cleanKey) { Any() }
        synchronized(lock) {
            if (initializedFeatures.contains(cleanKey)) return
            initBlock()
            initializedFeatures.add(cleanKey)
        }
    }

    fun isFeatureInitialized(featureKey: String): Boolean =
        initializedFeatures.contains(featureKey.trim())

    internal fun resetForTesting() {
        currentStageRef.set(Stage.STAGE_1_SHELL)
        stage1StartedAtMs.set(0L)
        firstFrameRendered.set(false)
        firstFrameAtMs.set(0L)
        stage3ScheduleInitiated.set(false)
        scheduledStage3Keys.clear()
        pendingStage3Tasks.clear()
        scheduledStage4Keys.clear()
        pendingStage4Tasks.clear()
        initializedFeatures.clear()
        featureLocks.clear()
    }

    private fun advanceStageAtLeast(target: Stage) {
        while (true) {
            val current = currentStageRef.get()
            if (current.ordinal >= target.ordinal) return
            if (currentStageRef.compareAndSet(current, target)) return
        }
    }

    private fun promoteToStage3AndDrain() {
        advanceStageAtLeast(Stage.STAGE_3_DEFERRED_FEATURES)
        val keys = pendingStage3Tasks.keys.toList()
        for (key in keys) {
            val block = pendingStage3Tasks.remove(key) ?: continue
            dispatchStage3(key, block)
        }
    }

    private fun promoteToStage4AndDrain() {
        advanceStageAtLeast(Stage.STAGE_4_BACKGROUND_SYNC)
        val keys = pendingStage4Tasks.keys.toList()
        for (key in keys) {
            val starter = pendingStage4Tasks.remove(key) ?: continue
            starter.invoke()
        }
    }

    private fun dispatchStage3(taskKey: String, block: () -> Unit) {
        ResourceAwareTaskCoordinator.enqueueUnique(
            taskKey = "stage3:$taskKey",
            priority = ResourceAwareTaskCoordinator.TaskPriority.P2_ESSENTIAL_DEFERRED,
            isCpuHeavy = false,
            persistTag = null,
            block = block
        )
    }

    private fun dispatchStage4(
        taskKey: String,
        priority: ResourceAwareTaskCoordinator.TaskPriority,
        block: () -> Unit
    ) {
        ResourceAwareTaskCoordinator.enqueueUnique(
            taskKey = "stage4:$taskKey",
            priority = priority,
            isCpuHeavy = false,
            persistTag = null,
            block = block
        )
    }

    private fun safeUptimeMs(): Long {
        val uptime = runCatching { SystemClock.uptimeMillis() }.getOrDefault(0L)
        return if (uptime > 0L) uptime else System.currentTimeMillis()
    }
}
