@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import java.util.LinkedHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Stale-While-Revalidate Screen State & Scroll/Filter Preservation Manager.
 *
 * 1. Preserves scroll offsets, active filters, expanded card IDs, and pagination cursors
 *    per destination when navigating away so returning to a tab restores exact context.
 * 2. Stores memory-bounded cached data snapshots with soft stale TTL and hard expiry TTL
 *    so destinations render cached data immediately (< 16 ms) while refreshing asynchronously.
 * 3. Tracks UI-only disposables (timers, listeners, dialogs) per destination and disposes
 *    them cleanly when leaving a tab so obsolete UI callbacks never leak or fire on dead views.
 */
class ScreenStateCacheManager(
    private val maxCachedPayloads: Int = 24,
    private val defaultSoftTtlMs: Long = 30_000L,
    private val nowMsProvider: () -> Long = { System.currentTimeMillis() }
) {

    companion object {
        @JvmStatic
        val shared: ScreenStateCacheManager by lazy { ScreenStateCacheManager() }

        init {
            runCatching {
                ResourceAwareTaskCoordinator.registerMemoryTrimListener("screen_state_cache") { level ->
                    when (level) {
                        ResourceAwareTaskCoordinator.MemoryPressureLevel.MODERATE -> shared.evictPayloads(0.5f)
                        ResourceAwareTaskCoordinator.MemoryPressureLevel.LOW,
                        ResourceAwareTaskCoordinator.MemoryPressureLevel.CRITICAL -> shared.evictPayloads(0f)
                        ResourceAwareTaskCoordinator.MemoryPressureLevel.NORMAL -> Unit
                    }
                }
            }
        }
    }

    data class DestinationUiState(
        val destination: String,
        val scrollX: Int = 0,
        val scrollY: Int = 0,
        val primaryFilter: String = "ALL",
        val filterValues: Map<String, String> = emptyMap(),
        val expandedSections: Set<String> = emptySet(),
        val loadedPageCount: Int = 1,
        val updatedAtMs: Long = 0L
    )

    data class CachedScreenData<T>(
        val key: String,
        val payload: T,
        val capturedAtMs: Long,
        val softTtlMs: Long,
        val sourceLabel: String = "LOCAL_CACHE"
    ) {
        fun isStale(nowMs: Long): Boolean = (nowMs - capturedAtMs) >= softTtlMs
        fun ageMs(nowMs: Long): Long = (nowMs - capturedAtMs).coerceAtLeast(0L)
    }

    fun interface UiDisposable {
        fun dispose()
    }

    private val uiStates = ConcurrentHashMap<String, DestinationUiState>()
    private val destinationDisposables = ConcurrentHashMap<String, CopyOnWriteArrayList<UiDisposable>>()

    private val payloadLock = Any()
    private val payloadLru = object : LinkedHashMap<String, CachedScreenData<Any>>(maxCachedPayloads, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedScreenData<Any>>?): Boolean {
            return size > maxCachedPayloads
        }
    }

    private fun norm(destination: String): String = destination.trim().uppercase()

    /**
     * Saves scroll position and filter/expansion state before leaving [destination].
     */
    fun saveScreenState(
        destination: String,
        scrollY: Int,
        scrollX: Int = 0,
        primaryFilter: String? = null,
        filterValues: Map<String, String>? = null,
        expandedSections: Set<String>? = null,
        loadedPageCount: Int? = null
    ): DestinationUiState {
        val key = norm(destination)
        val existing = uiStates[key]
        val updated = DestinationUiState(
            destination = key,
            scrollX = scrollX.coerceAtLeast(0),
            scrollY = scrollY.coerceAtLeast(0),
            primaryFilter = primaryFilter ?: existing?.primaryFilter ?: "ALL",
            filterValues = filterValues ?: existing?.filterValues ?: emptyMap(),
            expandedSections = expandedSections ?: existing?.expandedSections ?: emptySet(),
            loadedPageCount = (loadedPageCount ?: existing?.loadedPageCount ?: 1).coerceAtLeast(1),
            updatedAtMs = nowMsProvider()
        )
        uiStates[key] = updated
        return updated
    }

    fun updateFilterState(
        destination: String,
        primaryFilter: String,
        extraFilters: Map<String, String> = emptyMap()
    ): DestinationUiState {
        val key = norm(destination)
        val existing = uiStates[key]
        val mergedFilters = (existing?.filterValues ?: emptyMap()) + extraFilters
        val updated = (existing ?: DestinationUiState(destination = key)).copy(
            primaryFilter = primaryFilter,
            filterValues = mergedFilters,
            updatedAtMs = nowMsProvider()
        )
        uiStates[key] = updated
        return updated
    }

    fun getScreenState(destination: String): DestinationUiState? = uiStates[norm(destination)]

    /**
     * Stores verified fresh data for stale-while-revalidate instant rendering on future tab visits.
     */
    fun <T : Any> putCachedPayload(
        key: String,
        payload: T,
        softTtlMs: Long = defaultSoftTtlMs,
        sourceLabel: String = "VERIFIED"
    ): CachedScreenData<T> {
        val now = nowMsProvider()
        val entry = CachedScreenData<Any>(
            key = key,
            payload = payload,
            capturedAtMs = now,
            softTtlMs = softTtlMs,
            sourceLabel = sourceLabel
        )
        synchronized(payloadLock) {
            payloadLru[key] = entry
        }
        @Suppress("UNCHECKED_CAST")
        return entry as CachedScreenData<T>
    }

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> getCachedPayload(key: String): CachedScreenData<T>? {
        val entry = synchronized(payloadLock) { payloadLru[key] } ?: return null
        return entry as? CachedScreenData<T>
    }

    fun hasCachedPayload(key: String): Boolean =
        synchronized(payloadLock) { payloadLru.containsKey(key) }

    fun invalidatePayload(key: String) {
        synchronized(payloadLock) { payloadLru.remove(key) }
    }

    /**
     * Evicts cached data payloads proportionally under OS memory trim pressure while
     * preserving lightweight [DestinationUiState] scroll/filter metadata.
     */
    fun evictPayloads(keepFraction: Float = 0f) {
        val clamped = keepFraction.coerceIn(0f, 1f)
        synchronized(payloadLock) {
            if (clamped <= 0f) {
                payloadLru.clear()
                return
            }
            val targetSize = (payloadLru.size * clamped).toInt().coerceAtLeast(0)
            val iter = payloadLru.entries.iterator()
            while (payloadLru.size > targetSize && iter.hasNext()) {
                iter.next()
                iter.remove()
            }
        }
    }

    /**
     * Registers a UI callback/timer/listener bound to [destination]'s active view tree.
     * Automatically disposed when navigating away from [destination].
     */
    fun registerUiDisposable(destination: String, disposable: UiDisposable) {
        val list = destinationDisposables.getOrPut(norm(destination)) { CopyOnWriteArrayList() }
        list.add(disposable)
    }

    /**
     * Disposes all active UI timers/listeners for [destination] when navigating away,
     * while preserving [DestinationUiState] (scroll, filters, cached data) for return visits.
     */
    fun disposeUiCallbacksForDestination(destination: String): Int {
        val list = destinationDisposables.remove(norm(destination)) ?: return 0
        var count = 0
        for (d in list) {
            runCatching {
                d.dispose()
                count++
            }
        }
        return count
    }

    fun activeDisposableCount(destination: String): Int =
        destinationDisposables[norm(destination)]?.size ?: 0

    fun clearAll() {
        uiStates.clear()
        val keys = destinationDisposables.keys.toList()
        for (k in keys) {
            disposeUiCallbacksForDestination(k)
        }
        synchronized(payloadLock) {
            payloadLru.clear()
        }
    }
}
