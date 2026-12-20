@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.os.Handler
import android.os.Looper
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * 15-Second Non-Destructive Navigation Responsiveness & In-Flight Request Coalescing Controller.
 *
 * Enforces the mandatory 15,000 ms user-facing initial loading budget on every navigation
 * destination without blocking the main thread, without falsely reporting success on slow/failed
 * dependencies, and WITHOUT cancelling or discarding safely running background uploads, AI
 * validations, or synchronization tasks.
 */
class NavigationLoadBudgetController(
    private val budgetMs: Long = INITIAL_LOAD_BUDGET_MS,
    private val nowMsProvider: () -> Long = { System.currentTimeMillis() },
    private val timerScheduler: BudgetTimerScheduler = HandlerBudgetTimerScheduler()
) {

    companion object {
        const val INITIAL_LOAD_BUDGET_MS = 15_000L
        const val DEFAULT_DEDUP_COOLDOWN_MS = 2_500L

        @JvmStatic
        val shared: NavigationLoadBudgetController by lazy { NavigationLoadBudgetController() }
    }

    enum class DependencySource(val code: String, val displayName: String) {
        FIREBASE("FIREBASE", "Firebase Cloud Sync"),
        LOCAL_AI("LOCAL_AI", "Local / Remote AI Service"),
        BACKEND_API("BACKEND_API", "Shared Backend API"),
        NETWORK("NETWORK", "Network Interface"),
        LOCAL_STORAGE("LOCAL_STORAGE", "Local Database")
    }

    enum class LoadPhase {
        IDLE,
        RENDERING_SKELETON,
        RENDERING_CACHED_REFRESHING,
        FRESH_LOADED,
        STILL_LOADING_IN_BACKGROUND,
        TIMED_OUT_WAITING_FOR_FIREBASE,
        TIMED_OUT_WAITING_FOR_LOCAL_AI,
        TIMED_OUT_WAITING_FOR_BACKEND_API,
        TIMED_OUT_WAITING_FOR_NETWORK,
        TIMED_OUT_WAITING_FOR_LOCAL_STORAGE,
        LOAD_ERROR;

        val isSuccess: Boolean
            get() = this == FRESH_LOADED

        val isBudgetExceededState: Boolean
            get() = this == STILL_LOADING_IN_BACKGROUND ||
                this == TIMED_OUT_WAITING_FOR_FIREBASE ||
                this == TIMED_OUT_WAITING_FOR_LOCAL_AI ||
                this == TIMED_OUT_WAITING_FOR_BACKEND_API ||
                this == TIMED_OUT_WAITING_FOR_NETWORK ||
                this == TIMED_OUT_WAITING_FOR_LOCAL_STORAGE
    }

    data class TrackedDependency(
        val key: String,
        val source: DependencySource,
        val description: String,
        val startedAtMs: Long,
        val isBackgroundSafeTask: Boolean = false,
        val resolved: Boolean = false,
        val errorMessage: String? = null
    )

    data class DestinationBudgetSnapshot(
        val destination: String,
        val navigationGeneration: Long,
        val phase: LoadPhase,
        val hasCachedContent: Boolean,
        val freshDataArrived: Boolean,
        val startedAtMs: Long,
        val elapsedMs: Long,
        val budgetMs: Long,
        val pendingSources: List<DependencySource>,
        val slowDependencyPrimary: DependencySource?,
        val diagnosticMessage: String,
        val canRetry: Boolean,
        val backgroundTasksRunningCount: Int,
        val backgroundTasksAbortedCount: Int = 0
    )

    interface BudgetTimerScheduler {
        fun schedule(delayMs: Long, action: () -> Unit): BudgetCancellable
    }

    fun interface BudgetCancellable {
        fun cancel()
    }

    class HandlerBudgetTimerScheduler(
        private val handler: Handler = Handler(Looper.getMainLooper())
    ) : BudgetTimerScheduler {
        override fun schedule(delayMs: Long, action: () -> Unit): BudgetCancellable {
            val runnable = Runnable { action() }
            handler.postDelayed(runnable, delayMs.coerceAtLeast(0L))
            return BudgetCancellable { handler.removeCallbacks(runnable) }
        }
    }

    private class DestinationSession(
        val destination: String,
        val generation: Long,
        val startedAtMs: Long,
        @Volatile var hasCachedContent: Boolean,
        @Volatile var freshDataArrived: Boolean = false,
        @Volatile var budgetExpired: Boolean = false,
        @Volatile var fatalError: String? = null,
        @Volatile var retryAction: (() -> Unit)? = null,
        @Volatile var timerHandle: BudgetCancellable? = null
    ) {
        val dependencies = ConcurrentHashMap<String, TrackedDependency>()
        val uiListeners = CopyOnWriteArrayList<(DestinationBudgetSnapshot) -> Unit>()
    }

    private val generationCounter = AtomicLong(0L)
    private val sessions = ConcurrentHashMap<String, DestinationSession>()
    private val backgroundSafeTasksActive = ConcurrentHashMap<String, TrackedDependency>()
    private val abortedBackgroundTaskCounter = AtomicInteger(0)

    /**
     * Begins a new 15-second initial loading budget for [destination].
     * Immediately enters RENDERING_CACHED_REFRESHING if [hasCachedData] is true,
     * else RENDERING_SKELETON. Never blocks the UI thread.
     */
    fun beginNavigation(
        destination: String,
        hasCachedData: Boolean,
        onRetry: (() -> Unit)? = null,
        onStateChanged: ((DestinationBudgetSnapshot) -> Unit)? = null
    ): DestinationBudgetSnapshot {
        val normDest = normalizeDestination(destination)
        sessions[normDest]?.let { prev ->
            prev.timerHandle?.cancel()
            prev.uiListeners.clear()
        }

        val now = nowMsProvider()
        val gen = generationCounter.incrementAndGet()
        val session = DestinationSession(
            destination = normDest,
            generation = gen,
            startedAtMs = now,
            hasCachedContent = hasCachedData,
            retryAction = onRetry
        )
        if (onStateChanged != null) {
            session.uiListeners.add(onStateChanged)
        }
        sessions[normDest] = session

        session.timerHandle = timerScheduler.schedule(budgetMs) {
            onBudgetTimerFired(normDest, gen)
        }

        val snap = computeSnapshot(session, now)
        notifyUiListeners(session, snap)
        return snap
    }

    /**
     * Registers an asynchronous dependency contributing to [destination]'s fresh state.
     * When [isBackgroundSafeTask] is true (e.g., evidence upload, AI validation, Firestore sync),
     * navigating away or hitting the 15s budget NEVER aborts or discards the task.
     */
    fun registerDependency(
        destination: String,
        source: DependencySource,
        dependencyKey: String = source.code,
        description: String = source.displayName,
        isBackgroundSafeTask: Boolean = false
    ): DestinationBudgetSnapshot? {
        val normDest = normalizeDestination(destination)
        val now = nowMsProvider()
        val tracked = TrackedDependency(
            key = dependencyKey,
            source = source,
            description = description,
            startedAtMs = now,
            isBackgroundSafeTask = isBackgroundSafeTask
        )
        if (isBackgroundSafeTask) {
            backgroundSafeTasksActive["$normDest:$dependencyKey"] = tracked
        }
        val session = sessions[normDest] ?: return null
        session.dependencies[dependencyKey] = tracked
        val snap = computeSnapshot(session, now)
        notifyUiListeners(session, snap)
        return snap
    }

    /**
     * Marks a specific dependency resolved. When all non-background blocking dependencies
     * for [destination] resolve without error (or [markFreshDataLoaded] is called),
     * transitions to FRESH_LOADED.
     */
    fun markDependencyResolved(
        destination: String,
        dependencyKey: String
    ): DestinationBudgetSnapshot? {
        val normDest = normalizeDestination(destination)
        backgroundSafeTasksActive.remove("$normDest:$dependencyKey")
        val session = sessions[normDest] ?: return null
        val existing = session.dependencies[dependencyKey]
        if (existing != null) {
            session.dependencies[dependencyKey] = existing.copy(resolved = true, errorMessage = null)
        }
        val allResolved = session.dependencies.values.isNotEmpty() &&
            session.dependencies.values.all { it.resolved }
        if (allResolved && session.fatalError == null) {
            session.freshDataArrived = true
            session.budgetExpired = false
            session.timerHandle?.cancel()
        }
        val snap = computeSnapshot(session, nowMsProvider())
        notifyUiListeners(session, snap)
        return snap
    }

    /**
     * Explicitly marks verified fresh data loaded for [destination].
     * Cancels the 15-second budget timer cleanly.
     */
    fun markFreshDataLoaded(destination: String): DestinationBudgetSnapshot? {
        val normDest = normalizeDestination(destination)
        val session = sessions[normDest] ?: return null
        session.freshDataArrived = true
        session.budgetExpired = false
        session.fatalError = null
        session.dependencies.replaceAll { _, dep ->
            if (dep.isBackgroundSafeTask) dep else dep.copy(resolved = true, errorMessage = null)
        }
        session.timerHandle?.cancel()
        val snap = computeSnapshot(session, nowMsProvider())
        notifyUiListeners(session, snap)
        return snap
    }

    /**
     * Records an explicit dependency error. NEVER reports FRESH_LOADED on failure.
     */
    fun markDependencyFailed(
        destination: String,
        dependencyKey: String,
        source: DependencySource,
        errorMessage: String
    ): DestinationBudgetSnapshot? {
        val normDest = normalizeDestination(destination)
        backgroundSafeTasksActive.remove("$normDest:$dependencyKey")
        val session = sessions[normDest] ?: return null
        val now = nowMsProvider()
        val prev = session.dependencies[dependencyKey]
        session.dependencies[dependencyKey] = TrackedDependency(
            key = dependencyKey,
            source = source,
            description = prev?.description ?: source.displayName,
            startedAtMs = prev?.startedAtMs ?: now,
            isBackgroundSafeTask = prev?.isBackgroundSafeTask ?: false,
            resolved = false,
            errorMessage = errorMessage
        )
        session.fatalError = errorMessage
        session.freshDataArrived = false
        val snap = computeSnapshot(session, now)
        notifyUiListeners(session, snap)
        return snap
    }

    /**
     * Evaluates the budget state at current clock time (also invoked automatically at 15,000 ms).
     * Never terminates background tasks.
     */
    fun evaluateBudget(destination: String): DestinationBudgetSnapshot? {
        val normDest = normalizeDestination(destination)
        val session = sessions[normDest] ?: return null
        val now = nowMsProvider()
        if (!session.freshDataArrived && (now - session.startedAtMs) >= budgetMs) {
            session.budgetExpired = true
        }
        val snap = computeSnapshot(session, now)
        if (session.budgetExpired) {
            notifyUiListeners(session, snap)
        }
        return snap
    }

    /**
     * Triggers the user-initiated Retry action for [destination]: resets the 15-second UI budget
     * window and invokes [retryAction] without aborting any safely running background tasks.
     */
    fun retryDestination(destination: String): DestinationBudgetSnapshot? {
        val normDest = normalizeDestination(destination)
        val session = sessions[normDest] ?: return null
        val now = nowMsProvider()
        session.timerHandle?.cancel()
        session.budgetExpired = false
        session.fatalError = null

        val nextGen = generationCounter.incrementAndGet()
        val refreshed = DestinationSession(
            destination = normDest,
            generation = nextGen,
            startedAtMs = now,
            hasCachedContent = session.hasCachedContent,
            freshDataArrived = false,
            retryAction = session.retryAction
        )
        // Preserve unresolved background-safe tasks so they continue uninterrupted
        for ((k, dep) in session.dependencies) {
            if (!dep.resolved) {
                refreshed.dependencies[k] = dep.copy(errorMessage = null)
            }
        }
        refreshed.uiListeners.addAll(session.uiListeners)
        sessions[normDest] = refreshed

        refreshed.timerHandle = timerScheduler.schedule(budgetMs) {
            onBudgetTimerFired(normDest, nextGen)
        }

        val snap = computeSnapshot(refreshed, now)
        notifyUiListeners(refreshed, snap)
        refreshed.retryAction?.invoke()
        return snap
    }

    /**
     * Disposes UI-bound timers and UI callbacks for [fromDestination] when navigating away,
     * preventing Activity/View leaks while keeping background uploads, AI analysis, and sync running.
     */
    fun onNavigateAway(fromDestination: String) {
        val normDest = normalizeDestination(fromDestination)
        ResourceAwareTaskCoordinator.cancelByPrefix("ui_tab:$normDest:")
        val session = sessions[normDest] ?: return
        session.timerHandle?.cancel()
        session.timerHandle = null
        session.uiListeners.clear()
    }

    fun addUiListener(destination: String, listener: (DestinationBudgetSnapshot) -> Unit) {
        val session = sessions[normalizeDestination(destination)] ?: return
        session.uiListeners.add(listener)
    }

    fun getSnapshot(destination: String): DestinationBudgetSnapshot? {
        val session = sessions[normalizeDestination(destination)] ?: return null
        return computeSnapshot(session, nowMsProvider())
    }

    fun activeBackgroundSafeTaskCount(): Int = backgroundSafeTasksActive.size

    /**
     * Guaranteed 0: navigation budget expiry and tab switches never abort safe background work.
     */
    fun abortedBackgroundTaskCount(): Int = abortedBackgroundTaskCounter.get()

    private fun onBudgetTimerFired(destination: String, expectedGeneration: Long) {
        val session = sessions[destination] ?: return
        if (session.generation != expectedGeneration) return
        if (session.freshDataArrived) return
        session.budgetExpired = true
        val snap = computeSnapshot(session, nowMsProvider())
        notifyUiListeners(session, snap)
    }

    private fun computeSnapshot(session: DestinationSession, nowMs: Long): DestinationBudgetSnapshot {
        val elapsed = (nowMs - session.startedAtMs).coerceAtLeast(0L)
        val unresolved = session.dependencies.values.filter { !it.resolved }
        val pendingSources = unresolved.map { it.source }.distinct()
        val bgRunning = unresolved.count { it.isBackgroundSafeTask } +
            backgroundSafeTasksActive.keys.count { it.startsWith("${session.destination}:") && !session.dependencies.containsKey(it.substringAfter(":")) }
        val primarySlow = selectPrimarySlowDependency(unresolved)
        val budgetReached = session.budgetExpired || (!session.freshDataArrived && elapsed >= budgetMs)

        val phase = when {
            session.freshDataArrived -> LoadPhase.FRESH_LOADED
            budgetReached -> {
                when {
                    unresolved.isNotEmpty() && unresolved.all { it.isBackgroundSafeTask } ->
                        LoadPhase.STILL_LOADING_IN_BACKGROUND
                    primarySlow == DependencySource.NETWORK -> LoadPhase.TIMED_OUT_WAITING_FOR_NETWORK
                    primarySlow == DependencySource.FIREBASE -> LoadPhase.TIMED_OUT_WAITING_FOR_FIREBASE
                    primarySlow == DependencySource.LOCAL_AI -> LoadPhase.TIMED_OUT_WAITING_FOR_LOCAL_AI
                    primarySlow == DependencySource.BACKEND_API -> LoadPhase.TIMED_OUT_WAITING_FOR_BACKEND_API
                    primarySlow == DependencySource.LOCAL_STORAGE -> LoadPhase.TIMED_OUT_WAITING_FOR_LOCAL_STORAGE
                    else -> LoadPhase.STILL_LOADING_IN_BACKGROUND
                }
            }
            session.fatalError != null && unresolved.all { it.errorMessage != null } -> LoadPhase.LOAD_ERROR
            session.hasCachedContent -> LoadPhase.RENDERING_CACHED_REFRESHING
            else -> LoadPhase.RENDERING_SKELETON
        }

        val diagnostic = buildDiagnosticMessage(
            phase = phase,
            elapsedMs = elapsed,
            hasCached = session.hasCachedContent,
            unresolved = unresolved,
            primarySlow = primarySlow,
            fatalError = session.fatalError
        )

        return DestinationBudgetSnapshot(
            destination = session.destination,
            navigationGeneration = session.generation,
            phase = phase,
            hasCachedContent = session.hasCachedContent,
            freshDataArrived = session.freshDataArrived,
            startedAtMs = session.startedAtMs,
            elapsedMs = elapsed,
            budgetMs = budgetMs,
            pendingSources = pendingSources,
            slowDependencyPrimary = primarySlow,
            diagnosticMessage = diagnostic,
            canRetry = phase.isBudgetExceededState || phase == LoadPhase.LOAD_ERROR,
            backgroundTasksRunningCount = bgRunning,
            backgroundTasksAbortedCount = abortedBackgroundTaskCounter.get()
        )
    }

    private fun selectPrimarySlowDependency(unresolved: List<TrackedDependency>): DependencySource? {
        if (unresolved.isEmpty()) return null
        val priority = listOf(
            DependencySource.NETWORK,
            DependencySource.FIREBASE,
            DependencySource.LOCAL_AI,
            DependencySource.BACKEND_API,
            DependencySource.LOCAL_STORAGE
        )
        val nonBg = unresolved.filter { !it.isBackgroundSafeTask }
        val pool = if (nonBg.isNotEmpty()) nonBg else unresolved
        for (src in priority) {
            if (pool.any { it.source == src }) return src
        }
        return pool.first().source
    }

    private fun buildDiagnosticMessage(
        phase: LoadPhase,
        elapsedMs: Long,
        hasCached: Boolean,
        unresolved: List<TrackedDependency>,
        primarySlow: DependencySource?,
        fatalError: String?
    ): String {
        val sec = (elapsedMs / 1000L).coerceAtLeast(1L)
        val depSummary = if (unresolved.isEmpty()) {
            primarySlow?.displayName ?: "background refresh"
        } else {
            unresolved.joinToString(", ") { dep ->
                val errSuffix = dep.errorMessage?.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
                "${dep.source.displayName}: ${dep.description}$errSuffix"
            }
        }
        return when (phase) {
            LoadPhase.FRESH_LOADED -> "Fresh data verified (${elapsedMs} ms)."
            LoadPhase.RENDERING_CACHED_REFRESHING -> "Showing cached view while refreshing in background…"
            LoadPhase.RENDERING_SKELETON -> "Loading section data…"
            LoadPhase.STILL_LOADING_IN_BACKGROUND ->
                "STILL_LOADING_IN_BACKGROUND (${sec}s) — Safe background sync/analysis continues without interruption. Waiting on: $depSummary."
            LoadPhase.TIMED_OUT_WAITING_FOR_FIREBASE ->
                "TIMED_OUT_WAITING_FOR_FIREBASE (${sec}s) — ${if (hasCached) "Cached data shown; " else ""}Firebase Cloud Sync has not responded yet ($depSummary). Background tasks remain active."
            LoadPhase.TIMED_OUT_WAITING_FOR_LOCAL_AI ->
                "TIMED_OUT_WAITING_FOR_LOCAL_AI (${sec}s) — ${if (hasCached) "Cached data shown; " else ""}AI service check is slow ($depSummary). Background tasks remain active."
            LoadPhase.TIMED_OUT_WAITING_FOR_BACKEND_API ->
                "TIMED_OUT_WAITING_FOR_BACKEND_API (${sec}s) — ${if (hasCached) "Cached data shown; " else ""}Backend API is slow or unreachable ($depSummary). Background tasks remain active."
            LoadPhase.TIMED_OUT_WAITING_FOR_NETWORK ->
                "TIMED_OUT_WAITING_FOR_NETWORK (${sec}s) — ${if (hasCached) "Cached data shown; " else ""}Network connection is offline or stalled ($depSummary). Queued uploads remain safe."
            LoadPhase.TIMED_OUT_WAITING_FOR_LOCAL_STORAGE ->
                "TIMED_OUT_WAITING_FOR_LOCAL_STORAGE (${sec}s) — Local database query is still running ($depSummary)."
            LoadPhase.LOAD_ERROR ->
                "Data refresh failed: ${fatalError ?: depSummary}. Tap Retry to try again."
            LoadPhase.IDLE -> "Idle"
        }
    }

    private fun notifyUiListeners(
        session: DestinationSession,
        snapshot: DestinationBudgetSnapshot
    ) {
        for (listener in session.uiListeners) {
            runCatching { listener(snapshot) }
        }
    }

    private fun normalizeDestination(destination: String): String =
        destination.trim().uppercase()
}

/**
 * Thread-safe In-Flight Request Deduplicator & Cooldown Coalescer.
 *
 * Ensures that rapid tab switching (e.g. 5 rapid switches between HOME, DEVICES, PROFILE)
 * coalesces concurrent identical API/health-check requests into a single execution and
 * reuses the fresh result within [cooldownMs] unless [force] is explicitly requested.
 */
class InFlightRequestDeduplicator(
    private val nowMsProvider: () -> Long = { System.currentTimeMillis() },
    private val defaultExecutor: Executor = CoordinatorDbUiExecutor
) {
    private object CoordinatorDbUiExecutor : Executor {
        private val seq = AtomicLong(0L)
        override fun execute(command: Runnable) {
            ResourceAwareTaskCoordinator.executeDbOrUi(
                taskKey = "nav_dedup_${seq.incrementAndGet()}",
                priority = ResourceAwareTaskCoordinator.TaskPriority.P1_INTERACTIVE
            ) {
                command.run()
            }
        }
    }
    private class CoalescedSlot<T> {
        val inFlight = AtomicBoolean(false)
        val callbacks = CopyOnWriteArrayList<(Result<T>) -> Unit>()
        @Volatile var lastCompletedAtMs: Long = -1L
        @Volatile var lastValue: T? = null
    }

    private val slots = ConcurrentHashMap<String, CoalescedSlot<Any?>>()

    @Suppress("UNCHECKED_CAST")
    fun <T> executeAsync(
        key: String,
        cooldownMs: Long = NavigationLoadBudgetController.DEFAULT_DEDUP_COOLDOWN_MS,
        force: Boolean = false,
        executor: Executor = defaultExecutor,
        onResult: (Result<T>) -> Unit,
        block: () -> T
    ): Boolean {
        val slot = slots.getOrPut(key) { CoalescedSlot() } as CoalescedSlot<T>
        val now = nowMsProvider()

        if (!force && !slot.inFlight.get() && slot.lastCompletedAtMs >= 0L && (now - slot.lastCompletedAtMs) < cooldownMs) {
            val cached = slot.lastValue
            if (cached != null) {
                onResult(Result.success(cached))
                return false
            }
        }

        slot.callbacks.add(onResult)
        if (!slot.inFlight.compareAndSet(false, true)) {
            // Coalesced onto already-running in-flight request!
            return false
        }

        executor.execute {
            val outcome = runCatching { block() }
            if (outcome.isSuccess) {
                slot.lastValue = outcome.getOrNull()
                slot.lastCompletedAtMs = nowMsProvider()
            }
            val pending = ArrayList(slot.callbacks)
            slot.callbacks.clear()
            slot.inFlight.set(false)
            for (cb in pending) {
                runCatching { cb(outcome) }
            }
        }
        return true
    }

    fun isInFlight(key: String): Boolean = slots[key]?.inFlight?.get() == true

    fun invalidate(key: String) {
        slots.remove(key)
    }

    fun clearAll() {
        slots.clear()
    }
}
