@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.KeyguardManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.util.Log
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.Semaphore
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Central priority-based, memory- and thermal-aware task coordinator for StrictRecords.
 *
 * Replaces 40+ uncoordinated executors and raw threads with bounded execution lanes:
 * - [dbAndUiExecutor]: max 2 threads for P0/P1 DB & UI hydration.
 * - [networkAndUploadExecutor]: max 2 threads (throttled to 1 under MODERATE thermal / LOW memory;
 *   defers non-urgent P2 & all P3 under SEVERE_PLUS thermal / CRITICAL memory).
 * - [cpuHeavyExecutor] + [cpuHeavyGate]: single fair mutual-exclusion permit (`Semaphore(1, true)`)
 *   ensuring ML inference, OCR, and JPEG compression never execute concurrently.
 * - Bounded queue (capacity 128) with deduplication by `taskKey`, P3 backpressure eviction,
 *   and persistent P0/P2 recovery across restarts.
 */
object ResourceAwareTaskCoordinator {

    private const val TAG = "ResourceTaskCoord"
    private const val MAX_QUEUE_CAPACITY = 128
    private const val MAX_DEFERRED_CAPACITY = 64
    private const val PERSIST_PREFS = "strictrecords_coordinator_deferred_v1"

    enum class TaskPriority(val level: Int) {
        P0_CRITICAL(0),
        P1_INTERACTIVE(1),
        P2_ESSENTIAL_DEFERRED(2),
        P3_DEFERRABLE(3)
    }

    enum class MemoryPressureLevel {
        NORMAL,
        MODERATE,
        LOW,
        CRITICAL
    }

    enum class ThermalPressureLevel {
        NORMAL,
        MODERATE,
        SEVERE_PLUS
    }

    private enum class ExecutionLane {
        DB_OR_UI,
        NETWORK_OR_UPLOAD,
        CPU_HEAVY
    }

    private data class QueuedTask(
        val taskKey: String,
        val priority: TaskPriority,
        val lane: ExecutionLane,
        val isCpuHeavy: Boolean,
        val persistTag: String?,
        val enqueuedSeq: Long,
        val block: () -> Unit,
        val cancelled: AtomicBoolean = AtomicBoolean(false)
    )

    private fun daemonFactory(prefix: String): ThreadFactory {
        val idx = AtomicInteger(1)
        return ThreadFactory { r ->
            Thread(r, "$prefix-${idx.getAndIncrement()}").apply { isDaemon = true }
        }
    }

    private fun newBoundedExecutor(maxThreads: Int, prefix: String): ThreadPoolExecutor {
        return ThreadPoolExecutor(
            maxThreads,
            maxThreads,
            30L,
            TimeUnit.SECONDS,
            LinkedBlockingQueue(),
            daemonFactory(prefix)
        ).apply {
            allowCoreThreadTimeOut(true)
        }
    }

    private val dbAndUiExecutor = newBoundedExecutor(2, "SR-DbUi")
    private val networkAndUploadExecutor = newBoundedExecutor(2, "SR-Net")
    private val cpuHeavyExecutor = newBoundedExecutor(1, "SR-CpuHeavy")
    private val timerExecutor = Executors.newSingleThreadScheduledExecutor(daemonFactory("SR-Timer"))

    private val cpuHeavyGate = Semaphore(1, true)
    private val cpuHeavyThreadDepth = ThreadLocal.withInitial { 0 }

    private val initialized = AtomicBoolean(false)
    private val thermalListenerRegistered = AtomicBoolean(false)
    @Volatile
    private var appContext: Context? = null
    @Volatile
    private var thermalStatusListener: Any? = null

    private val memoryPressure = AtomicReference(MemoryPressureLevel.NORMAL)
    private val thermalPressure = AtomicReference(ThermalPressureLevel.NORMAL)
    private val appInForeground = AtomicBoolean(false)

    private val memoryListeners = ConcurrentHashMap<String, (MemoryPressureLevel) -> Unit>()
    private val thermalListeners = ConcurrentHashMap<String, (ThermalPressureLevel) -> Unit>()
    private val deferredPersistHandlers = ConcurrentHashMap<String, (Context, String) -> Unit>()

    private val queueLock = Any()
    private val pendingTasks = LinkedHashMap<String, QueuedTask>()
    private val deferredTasks = LinkedHashMap<String, QueuedTask>()
    private val seqGen = AtomicLong(0L)

    private val dbUiActiveCount = AtomicInteger(0)
    private val netActiveCount = AtomicInteger(0)
    private val cpuHeavyActiveCount = AtomicInteger(0)

    private val totalEnqueued = AtomicLong(0L)
    private val totalDeduplicated = AtomicLong(0L)
    private val totalEvicted = AtomicLong(0L)
    private val totalCompleted = AtomicLong(0L)

    private val scheduledTasks = ConcurrentHashMap<String, ScheduledFuture<*>>()
    private val activeKeys = CopyOnWriteArraySet<String>()

    fun initialize(context: Context) {
        val app = context.applicationContext ?: context
        appContext = app
        if (initialized.compareAndSet(false, true)) {
            runCatching { AppForegroundTracker.ensureRegistered(app) }
        }
        registerPlatformThermalListener(app)
        // Asynchronously check/restore persisted deferred P0/P2 specs without blocking Stage 1 startup
        if (hasPersistedDeferredSpecs(app)) {
            scheduleOnce("coordinator_restore_persisted", 1_500L, TaskPriority.P2_ESSENTIAL_DEFERRED) {
                restorePersistedDeferredSpecs(app)
            }
        }
    }

    private fun registerPlatformThermalListener(app: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        if (!thermalListenerRegistered.compareAndSet(false, true)) return
        runCatching {
            val pm = app.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: run {
                thermalListenerRegistered.set(false)
                return
            }
            updateThermalStatus(pm.currentThermalStatus)
            val listener = PowerManager.OnThermalStatusChangedListener { status ->
                updateThermalStatus(status)
            }
            pm.addThermalStatusListener(listener)
            thermalStatusListener = listener
        }.onFailure {
            thermalListenerRegistered.set(false)
        }
    }

    internal fun updateThermalStatus(androidThermalStatus: Int) {
        val next = when {
            androidThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE -> ThermalPressureLevel.SEVERE_PLUS
            androidThermalStatus == PowerManager.THERMAL_STATUS_MODERATE -> ThermalPressureLevel.MODERATE
            else -> ThermalPressureLevel.NORMAL
        }
        setThermalPressure(next)
    }

    internal fun setThermalPressure(next: ThermalPressureLevel) {
        val prev = thermalPressure.getAndSet(next)
        if (prev != next) {
            thermalListeners.values.forEach { listener ->
                runCatching { listener(next) }
            }
            if (next != ThermalPressureLevel.SEVERE_PLUS) {
                drainDeferredQueue()
            }
        }
    }

    fun onTrimMemory(level: Int) {
        val next = mapTrimLevelToPressure(level)
        val prev = memoryPressure.getAndSet(next)
        if (level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            appInForeground.set(false)
        }
        // Always notify memory trim listeners on trim events >= MODERATE or level transitions
        if (prev != next || next != MemoryPressureLevel.NORMAL) {
            memoryListeners.values.forEach { listener ->
                runCatching { listener(next) }
            }
        }
        if (next == MemoryPressureLevel.NORMAL || next == MemoryPressureLevel.MODERATE) {
            drainDeferredQueue()
        }
    }

    private fun mapTrimLevelToPressure(level: Int): MemoryPressureLevel {
        return when {
            level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE -> MemoryPressureLevel.CRITICAL
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> MemoryPressureLevel.CRITICAL
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> MemoryPressureLevel.LOW
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> MemoryPressureLevel.LOW
            level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> MemoryPressureLevel.MODERATE
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE -> MemoryPressureLevel.MODERATE
            else -> MemoryPressureLevel.NORMAL
        }
    }

    fun onAppForegroundChanged(inForeground: Boolean) {
        appInForeground.set(inForeground)
        BatteryExecutionManager.syncUiForegroundFromCoordinator(inForeground)
        if (inForeground) {
            // Returning to foreground gently recovers NORMAL memory expectation unless OS trims again
            if (memoryPressure.get() == MemoryPressureLevel.MODERATE) {
                memoryPressure.set(MemoryPressureLevel.NORMAL)
            }
            drainDeferredQueue()
        }
    }

    fun onScreenLockedChanged(locked: Boolean) {
        if (!locked) {
            drainDeferredQueue()
        }
    }

    fun currentMemoryPressure(): MemoryPressureLevel = memoryPressure.get()

    fun currentThermalPressure(): ThermalPressureLevel = thermalPressure.get()

    fun isDeviceScreenLockedOrIdle(): Boolean {
        val mode = BatteryExecutionManager.currentMode()
        if (mode == BatteryExecutionManager.ExecutionMode.LOCKED_IDLE) {
            return true
        }
        val ctx = appContext
        if (ctx != null) {
            val pm = runCatching { ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager }.getOrNull()
            if (pm != null && !pm.isInteractive) return true
            val km = runCatching { ctx.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager }.getOrNull()
            if (km != null && km.isKeyguardLocked) return true
            if (!appInForeground.get() && runCatching { StrictRecordsPowerManager.isSuspended(ctx) }.getOrDefault(false)) {
                return true
            }
        }
        return !appInForeground.get() && !BatteryExecutionManager.shouldAllowBackgroundPolling()
    }

    fun registerMemoryTrimListener(key: String, listener: (MemoryPressureLevel) -> Unit) {
        if (key.isNotBlank()) {
            memoryListeners[key] = listener
        }
    }

    fun unregisterMemoryTrimListener(key: String) {
        memoryListeners.remove(key)
    }

    fun registerThermalListener(key: String, listener: (ThermalPressureLevel) -> Unit) {
        if (key.isNotBlank()) {
            thermalListeners[key] = listener
        }
    }

    fun unregisterThermalListener(key: String) {
        thermalListeners.remove(key)
    }

    fun registerDeferredPersistHandler(persistTag: String, handler: (Context, String) -> Unit) {
        if (persistTag.isNotBlank()) {
            deferredPersistHandlers[persistTag] = handler
        }
    }

    fun enqueueUnique(
        taskKey: String,
        priority: TaskPriority,
        isCpuHeavy: Boolean = false,
        persistTag: String? = null,
        block: () -> Unit
    ): Boolean {
        val lane = if (isCpuHeavy) ExecutionLane.CPU_HEAVY else ExecutionLane.DB_OR_UI
        return enqueueOnLane(
            rawKey = taskKey,
            priority = priority,
            lane = lane,
            isCpuHeavy = isCpuHeavy,
            persistTag = persistTag,
            block = block
        )
    }

    fun executeDbOrUi(
        taskKey: String,
        priority: TaskPriority = TaskPriority.P1_INTERACTIVE,
        block: () -> Unit
    ) {
        enqueueOnLane(
            rawKey = taskKey,
            priority = priority,
            lane = ExecutionLane.DB_OR_UI,
            isCpuHeavy = false,
            persistTag = null,
            block = block
        )
    }

    fun executeNetworkOrUpload(
        taskKey: String,
        priority: TaskPriority = TaskPriority.P2_ESSENTIAL_DEFERRED,
        block: () -> Unit
    ) {
        enqueueOnLane(
            rawKey = taskKey,
            priority = priority,
            lane = ExecutionLane.NETWORK_OR_UPLOAD,
            isCpuHeavy = false,
            persistTag = null,
            block = block
        )
    }

    private fun enqueueOnLane(
        rawKey: String,
        priority: TaskPriority,
        lane: ExecutionLane,
        isCpuHeavy: Boolean,
        persistTag: String?,
        block: () -> Unit
    ): Boolean {
        val taskKey = rawKey.ifBlank { "anon_${seqGen.incrementAndGet()}" }
        val task = QueuedTask(
            taskKey = taskKey,
            priority = priority,
            lane = lane,
            isCpuHeavy = isCpuHeavy,
            persistTag = persistTag,
            enqueuedSeq = seqGen.incrementAndGet(),
            block = block
        )

        var shouldDispatchNow = false
        synchronized(queueLock) {
            if (pendingTasks.containsKey(taskKey) || deferredTasks.containsKey(taskKey)) {
                totalDeduplicated.incrementAndGet()
                return false
            }

            if (shouldDeferNow(priority, lane)) {
                addToDeferredLocked(task)
                persistSpecIfEligible(task)
                return true
            }

            if (pendingTasks.size >= MAX_QUEUE_CAPACITY) {
                val evicted = evictLowestPriorityLocked(incomingPriority = priority)
                if (!evicted) {
                    if (priority == TaskPriority.P3_DEFERRABLE) {
                        addToDeferredLocked(task)
                        return false
                    }
                    // For P0/P1 we never silently drop; if queue is completely saturated with P0/P1,
                    // still accept into pendingTasks so critical work executes.
                }
            }

            pendingTasks[taskKey] = task
            persistSpecIfEligible(task)
            totalEnqueued.incrementAndGet()
            shouldDispatchNow = true
        }

        if (shouldDispatchNow) {
            scheduleLaneDispatch(lane)
        }
        return true
    }

    private fun shouldDeferNow(priority: TaskPriority, lane: ExecutionLane): Boolean {
        val thermal = thermalPressure.get()
        val memory = memoryPressure.get()
        return when (priority) {
            TaskPriority.P0_CRITICAL, TaskPriority.P1_INTERACTIVE -> false
            TaskPriority.P2_ESSENTIAL_DEFERRED -> {
                (lane == ExecutionLane.NETWORK_OR_UPLOAD || lane == ExecutionLane.CPU_HEAVY) &&
                    (thermal == ThermalPressureLevel.SEVERE_PLUS || memory == MemoryPressureLevel.CRITICAL)
            }
            TaskPriority.P3_DEFERRABLE -> {
                thermal == ThermalPressureLevel.SEVERE_PLUS ||
                    memory == MemoryPressureLevel.CRITICAL ||
                    isDeviceScreenLockedOrIdle()
            }
        }
    }

    private fun evictLowestPriorityLocked(incomingPriority: TaskPriority): Boolean {
        // Prefer evicting oldest P3_DEFERRABLE first
        val p3Candidate = pendingTasks.values.firstOrNull { it.priority == TaskPriority.P3_DEFERRABLE }
        if (p3Candidate != null) {
            pendingTasks.remove(p3Candidate.taskKey)
            totalEvicted.incrementAndGet()
            return true
        }
        // Only evict P2 when incoming is P0/P1, and preserve it in deferredTasks + persistence
        if (incomingPriority.level <= TaskPriority.P1_INTERACTIVE.level) {
            val p2Candidate = pendingTasks.values.firstOrNull { it.priority == TaskPriority.P2_ESSENTIAL_DEFERRED }
            if (p2Candidate != null) {
                pendingTasks.remove(p2Candidate.taskKey)
                addToDeferredLocked(p2Candidate)
                persistSpecIfEligible(p2Candidate)
                totalEvicted.incrementAndGet()
                return true
            }
        }
        return false
    }

    private fun addToDeferredLocked(task: QueuedTask) {
        if (deferredTasks.containsKey(task.taskKey)) return
        if (deferredTasks.size >= MAX_DEFERRED_CAPACITY) {
            val dropP3 = deferredTasks.values.firstOrNull { it.priority == TaskPriority.P3_DEFERRABLE }
                ?: deferredTasks.values.firstOrNull()
            if (dropP3 != null) {
                deferredTasks.remove(dropP3.taskKey)
                totalEvicted.incrementAndGet()
            }
        }
        deferredTasks[task.taskKey] = task
    }

    private fun scheduleLaneDispatch(lane: ExecutionLane) {
        val executor = when (lane) {
            ExecutionLane.DB_OR_UI -> dbAndUiExecutor
            ExecutionLane.NETWORK_OR_UPLOAD -> networkAndUploadExecutor
            ExecutionLane.CPU_HEAVY -> cpuHeavyExecutor
        }
        runCatching {
            executor.execute {
                drainLane(lane)
            }
        }.onFailure { err ->
            Log.w(TAG, "Failed to dispatch on lane $lane: ${err.message}")
        }
    }

    private fun maxNetworkConcurrency(): Int {
        val thermal = thermalPressure.get()
        val memory = memoryPressure.get()
        return when {
            thermal == ThermalPressureLevel.SEVERE_PLUS || memory == MemoryPressureLevel.CRITICAL -> 1
            thermal == ThermalPressureLevel.MODERATE || memory == MemoryPressureLevel.LOW -> 1
            else -> 2
        }
    }

    private fun drainLane(lane: ExecutionLane) {
        while (true) {
            if (lane == ExecutionLane.NETWORK_OR_UPLOAD && netActiveCount.get() >= maxNetworkConcurrency()) {
                return
            }
            val nextTask: QueuedTask? = synchronized(queueLock) {
                if (lane == ExecutionLane.NETWORK_OR_UPLOAD && netActiveCount.get() >= maxNetworkConcurrency()) {
                    return@synchronized null
                }
                val candidate = pendingTasks.values
                    .asSequence()
                    .filter { it.lane == lane && !it.cancelled.get() }
                    .minWithOrNull(compareBy<QueuedTask> { it.priority.level }.thenBy { it.enqueuedSeq })
                    ?: return@synchronized null

                if (shouldDeferNow(candidate.priority, candidate.lane)) {
                    pendingTasks.remove(candidate.taskKey)
                    addToDeferredLocked(candidate)
                    persistSpecIfEligible(candidate)
                    return@synchronized null
                }
                pendingTasks.remove(candidate.taskKey)
                candidate
            }

            if (nextTask == null) return

            val activeCounter = when (lane) {
                ExecutionLane.DB_OR_UI -> dbUiActiveCount
                ExecutionLane.NETWORK_OR_UPLOAD -> netActiveCount
                ExecutionLane.CPU_HEAVY -> cpuHeavyActiveCount
            }
            activeCounter.incrementAndGet()
            activeKeys.add(nextTask.taskKey)
            try {
                if (!nextTask.cancelled.get()) {
                    if (nextTask.isCpuHeavy) {
                        runWithCpuHeavyPermit(nextTask.priority, 30_000L) {
                            if (!nextTask.cancelled.get()) {
                                nextTask.block()
                            }
                        }
                    } else {
                        nextTask.block()
                    }
                    totalCompleted.incrementAndGet()
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Task '${nextTask.taskKey}' failed: ${t.javaClass.simpleName}: ${t.message}")
            } finally {
                activeKeys.remove(nextTask.taskKey)
                activeCounter.decrementAndGet()
                removePersistedSpec(nextTask.taskKey)
            }
        }
    }

    private fun drainDeferredQueue() {
        val readyLanes = linkedSetOf<ExecutionLane>()
        synchronized(queueLock) {
            if (deferredTasks.isEmpty()) return
            val iter = deferredTasks.entries.iterator()
            while (iter.hasNext() && pendingTasks.size < MAX_QUEUE_CAPACITY) {
                val entry = iter.next()
                val task = entry.value
                if (task.cancelled.get()) {
                    iter.remove()
                    removePersistedSpec(task.taskKey)
                    continue
                }
                if (!shouldDeferNow(task.priority, task.lane)) {
                    iter.remove()
                    if (!pendingTasks.containsKey(task.taskKey)) {
                        pendingTasks[task.taskKey] = task
                        readyLanes.add(task.lane)
                    }
                }
            }
        }
        readyLanes.forEach { scheduleLaneDispatch(it) }
    }

    fun cancelByKey(taskKey: String): Boolean {
        var removed = false
        synchronized(queueLock) {
            pendingTasks.remove(taskKey)?.let {
                it.cancelled.set(true)
                removed = true
            }
            deferredTasks.remove(taskKey)?.let {
                it.cancelled.set(true)
                removed = true
            }
        }
        scheduledTasks.remove(taskKey)?.let { future ->
            future.cancel(false)
            removed = true
        }
        removePersistedSpec(taskKey)
        return removed
    }

    fun cancelByPrefix(prefix: String): Int {
        if (prefix.isBlank()) return 0
        var count = 0
        synchronized(queueLock) {
            val pIter = pendingTasks.entries.iterator()
            while (pIter.hasNext()) {
                val e = pIter.next()
                if (e.key.startsWith(prefix)) {
                    e.value.cancelled.set(true)
                    pIter.remove()
                    removePersistedSpec(e.key)
                    count++
                }
            }
            val dIter = deferredTasks.entries.iterator()
            while (dIter.hasNext()) {
                val e = dIter.next()
                if (e.key.startsWith(prefix)) {
                    e.value.cancelled.set(true)
                    dIter.remove()
                    removePersistedSpec(e.key)
                    count++
                }
            }
        }
        val sIter = scheduledTasks.entries.iterator()
        while (sIter.hasNext()) {
            val e = sIter.next()
            if (e.key.startsWith(prefix)) {
                e.value.cancel(false)
                sIter.remove()
                count++
            }
        }
        return count
    }

    fun <T> runWithCpuHeavyPermit(
        priority: TaskPriority = TaskPriority.P1_INTERACTIVE,
        timeoutMs: Long = 15_000L,
        block: () -> T
    ): T? {
        if (priority == TaskPriority.P3_DEFERRABLE && !canRunHeavyMlOrBackgroundWork()) {
            return null
        }
        val depth = cpuHeavyThreadDepth.get() ?: 0
        if (depth > 0) {
            cpuHeavyThreadDepth.set(depth + 1)
            return try {
                block()
            } finally {
                cpuHeavyThreadDepth.set(depth)
            }
        }
        val acquired = runCatching {
            cpuHeavyGate.tryAcquire(timeoutMs.coerceAtLeast(1L), TimeUnit.MILLISECONDS)
        }.getOrDefault(false)
        if (!acquired) return null
        cpuHeavyThreadDepth.set(1)
        return try {
            block()
        } finally {
            cpuHeavyThreadDepth.set(0)
            cpuHeavyGate.release()
        }
    }

    fun tryAcquireCpuHeavyPermit(): Boolean {
        val depth = cpuHeavyThreadDepth.get() ?: 0
        if (depth > 0) {
            cpuHeavyThreadDepth.set(depth + 1)
            return true
        }
        val acquired = cpuHeavyGate.tryAcquire()
        if (acquired) {
            cpuHeavyThreadDepth.set(1)
        }
        return acquired
    }

    fun releaseCpuHeavyPermit() {
        val depth = cpuHeavyThreadDepth.get() ?: 0
        when {
            depth > 1 -> cpuHeavyThreadDepth.set(depth - 1)
            depth == 1 -> {
                cpuHeavyThreadDepth.set(0)
                cpuHeavyGate.release()
            }
            else -> {
                runCatching {
                    Log.w(TAG, "releaseCpuHeavyPermit() called on thread not holding permit (depth=$depth); ignoring.")
                }
            }
        }
    }

    fun canRunHeavyMlOrBackgroundWork(): Boolean {
        return thermalPressure.get() != ThermalPressureLevel.SEVERE_PLUS &&
            memoryPressure.get() != MemoryPressureLevel.CRITICAL
    }

    /**
     * Schedules a periodic lightweight timer tick that dispatches work onto the bounded
     * coordinator lanes instead of dedicating per-service thread pools.
     */
    fun schedulePeriodic(
        taskKey: String,
        initialDelayMs: Long,
        periodMs: Long,
        priority: TaskPriority = TaskPriority.P2_ESSENTIAL_DEFERRED,
        isNetworkWork: Boolean = false,
        block: () -> Unit
    ): ScheduledFuture<*>? {
        scheduledTasks.remove(taskKey)?.cancel(false)
        val safePeriod = periodMs.coerceAtLeast(250L)
        val safeInitial = initialDelayMs.coerceAtLeast(0L)
        val future = runCatching {
            timerExecutor.scheduleWithFixedDelay(
                {
                    if (isNetworkWork) {
                        executeNetworkOrUpload(taskKey, priority, block)
                    } else {
                        executeDbOrUi(taskKey, priority, block)
                    }
                },
                safeInitial,
                safePeriod,
                TimeUnit.MILLISECONDS
            )
        }.getOrNull()
        if (future != null) {
            scheduledTasks[taskKey] = future
        }
        return future
    }

    fun scheduleOnce(
        taskKey: String,
        delayMs: Long,
        priority: TaskPriority = TaskPriority.P2_ESSENTIAL_DEFERRED,
        isNetworkWork: Boolean = false,
        block: () -> Unit
    ): ScheduledFuture<*>? {
        scheduledTasks.remove(taskKey)?.cancel(false)
        val future = runCatching {
            timerExecutor.schedule(
                {
                    scheduledTasks.remove(taskKey)
                    if (isNetworkWork) {
                        executeNetworkOrUpload(taskKey, priority, block)
                    } else {
                        executeDbOrUi(taskKey, priority, block)
                    }
                },
                delayMs.coerceAtLeast(0L),
                TimeUnit.MILLISECONDS
            )
        }.getOrNull()
        if (future != null) {
            scheduledTasks[taskKey] = future
        }
        return future
    }

    private fun persistSpecIfEligible(task: QueuedTask) {
        val tag = task.persistTag ?: return
        if (task.priority != TaskPriority.P0_CRITICAL && task.priority != TaskPriority.P2_ESSENTIAL_DEFERRED) return
        val ctx = appContext ?: return
        runCatching {
            ctx.getSharedPreferences(PERSIST_PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(task.taskKey, "${task.priority.name}|$tag|${System.currentTimeMillis()}")
                .apply()
        }
    }

    private fun removePersistedSpec(taskKey: String) {
        val ctx = appContext ?: return
        runCatching {
            val prefs = ctx.getSharedPreferences(PERSIST_PREFS, Context.MODE_PRIVATE)
            if (prefs.contains(taskKey)) {
                prefs.edit().remove(taskKey).apply()
            }
        }
    }

    private fun hasPersistedDeferredSpecs(ctx: Context): Boolean {
        return runCatching {
            ctx.getSharedPreferences(PERSIST_PREFS, Context.MODE_PRIVATE).all.isNotEmpty()
        }.getOrDefault(false)
    }

    private fun restorePersistedDeferredSpecs(ctx: Context) {
        val entries = runCatching {
            ctx.getSharedPreferences(PERSIST_PREFS, Context.MODE_PRIVATE).all.toMap()
        }.getOrDefault(emptyMap())
        if (entries.isEmpty()) return

        val handledTags = mutableSetOf<String>()
        for ((key, rawVal) in entries) {
            val spec = rawVal?.toString().orEmpty()
            val parts = spec.split("|")
            val tag = parts.getOrNull(1).orEmpty()
            removePersistedSpec(key)
            if (tag.isBlank() || !handledTags.add(tag)) continue
            val customHandler = deferredPersistHandlers[tag]
            if (customHandler != null) {
                runCatching { customHandler(ctx, key) }
                continue
            }
            when (tag) {
                "firebase_sync" -> runCatching { FirebaseRecoverySyncWorker.enqueueImmediateWhenConnected(ctx) }
                "supabase_sync" -> runCatching { SupabaseRecoverySyncWorker.enqueueImmediateWhenConnected(ctx) }
                "points_sync" -> runCatching { PointsCloudSync.request(ctx) }
                "proof_eval" -> runCatching {
                    ProofEvaluationManager.resumePendingEvaluations(ctx, StrictRecordsLocalDb.getInstance(ctx))
                }
            }
        }
    }

    fun getDiagnosticsSnapshot(): Map<String, Any?> {
        val queuedCount: Int
        val deferredCount: Int
        synchronized(queueLock) {
            queuedCount = pendingTasks.size
            deferredCount = deferredTasks.size
        }
        val persistedCount = appContext?.let { ctx ->
            runCatching { ctx.getSharedPreferences(PERSIST_PREFS, Context.MODE_PRIVATE).all.size }.getOrDefault(0)
        } ?: 0
        return linkedMapOf(
            "initialized" to initialized.get(),
            "memoryPressure" to memoryPressure.get().name,
            "thermalPressure" to thermalPressure.get().name,
            "inForeground" to appInForeground.get(),
            "screenLockedOrIdle" to isDeviceScreenLockedOrIdle(),
            "queuedCount" to queuedCount,
            "deferredCount" to deferredCount,
            "persistedCount" to persistedCount,
            "cpuHeavyPermitAvailable" to cpuHeavyGate.availablePermits(),
            "dbUiActiveCount" to dbUiActiveCount.get(),
            "netUploadActiveCount" to netActiveCount.get(),
            "netMaxConcurrency" to maxNetworkConcurrency(),
            "totalEnqueued" to totalEnqueued.get(),
            "totalDeduplicated" to totalDeduplicated.get(),
            "totalEvicted" to totalEvicted.get(),
            "totalCompleted" to totalCompleted.get(),
            "memoryListenerCount" to memoryListeners.size,
            "thermalListenerCount" to thermalListeners.size,
            "scheduledTaskCount" to scheduledTasks.size
        )
    }

    internal fun resetForTesting() {
        synchronized(queueLock) {
            pendingTasks.values.forEach { it.cancelled.set(true) }
            deferredTasks.values.forEach { it.cancelled.set(true) }
            pendingTasks.clear()
            deferredTasks.clear()
        }
        scheduledTasks.values.forEach { runCatching { it.cancel(false) } }
        scheduledTasks.clear()
        memoryListeners.clear()
        thermalListeners.clear()
        deferredPersistHandlers.clear()
        memoryPressure.set(MemoryPressureLevel.NORMAL)
        thermalPressure.set(ThermalPressureLevel.NORMAL)
        appInForeground.set(false)
        totalEnqueued.set(0L)
        totalDeduplicated.set(0L)
        totalEvicted.set(0L)
        totalCompleted.set(0L)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val listener = thermalStatusListener as? PowerManager.OnThermalStatusChangedListener
            val ctx = appContext
            if (listener != null && ctx != null) {
                runCatching {
                    (ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager)
                        ?.removeThermalStatusListener(listener)
                }
            }
        }
        thermalStatusListener = null
        thermalListenerRegistered.set(false)
        initialized.set(false)
        appContext = null
    }
}
