@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

/**
 * Deterministic, Memory-Safe Pagination Controller for Large Evidence, Audit & Ledger Histories.
 *
 * Replaces O(N) full-history view inflation with incremental 20-item pages (`Load More`),
 * supporting filter predicates before slicing so switching filters or loading more items
 * never stalls the UI thread.
 */
class PaginatedHistoryLoader<T>(
    private val pageSize: Int = DEFAULT_PAGE_SIZE
) {
    companion object {
        const val DEFAULT_PAGE_SIZE = 20
    }

    init {
        require(pageSize >= 1) { "pageSize must be >= 1" }
    }

    data class PageSlice<T>(
        val newPageItems: List<T>,
        val visibleItems: List<T>,
        val pageIndex: Int,
        val pageSize: Int,
        val loadedPages: Int,
        val totalFilteredCount: Int,
        val totalRawCount: Int,
        val hasMore: Boolean,
        val remainingCount: Int,
        val filterKey: String
    )

    @Volatile
    private var allItems: List<T> = emptyList()

    @Volatile
    private var filteredItems: List<T> = emptyList()

    @Volatile
    private var activeFilterKey: String = "ALL"

    @Volatile
    private var activePredicate: (T) -> Boolean = { true }

    @Volatile
    private var loadedPagesCount: Int = 1

    /**
     * Sets the backing list and computes the initial page slice (or restores [initialLoadedPages]
     * when returning to a screen whose pagination depth was preserved in [ScreenStateCacheManager]).
     */
    @Synchronized
    fun setSourceItems(
        items: List<T>,
        filterKey: String = activeFilterKey,
        initialLoadedPages: Int = 1,
        predicate: (T) -> Boolean = activePredicate
    ): PageSlice<T> {
        allItems = items.toList()
        activeFilterKey = filterKey
        activePredicate = predicate
        filteredItems = allItems.filter(predicate)
        loadedPagesCount = initialLoadedPages.coerceAtLeast(1)
        return buildSlice(pageIndex = (loadedPagesCount - 1).coerceAtLeast(0))
    }

    /**
     * Applies a new filter without re-fetching from disk/network, resetting pagination to page 1.
     */
    @Synchronized
    fun applyFilter(
        filterKey: String,
        predicate: (T) -> Boolean
    ): PageSlice<T> {
        activeFilterKey = filterKey
        activePredicate = predicate
        filteredItems = allItems.filter(predicate)
        loadedPagesCount = 1
        return buildSlice(pageIndex = 0)
    }

    /**
     * Advances by one page (`pageSize` items) and returns both [PageSlice.newPageItems]
     * (so RecyclerView/LinearLayout can append ONLY the new 20 views without re-inflating!)
     * and cumulative [PageSlice.visibleItems].
     */
    @Synchronized
    fun loadMore(): PageSlice<T> {
        val maxPages = maxPageCount(filteredItems.size)
        if (loadedPagesCount < maxPages) {
            loadedPagesCount++
        }
        return buildSlice(pageIndex = (loadedPagesCount - 1).coerceAtLeast(0))
    }

    @Synchronized
    fun currentSlice(): PageSlice<T> =
        buildSlice(pageIndex = (loadedPagesCount - 1).coerceAtLeast(0))

    @Synchronized
    fun currentLoadedPages(): Int = loadedPagesCount

    private fun maxPageCount(total: Int): Int {
        if (total <= 0) return 1
        return ((total + pageSize - 1) / pageSize).coerceAtLeast(1)
    }

    private fun buildSlice(pageIndex: Int): PageSlice<T> {
        val totalFiltered = filteredItems.size
        val visibleEnd = (loadedPagesCount * pageSize).coerceAtMost(totalFiltered)
        val pageStart = (pageIndex * pageSize).coerceAtMost(visibleEnd)
        val newItems = if (pageStart < visibleEnd) {
            filteredItems.subList(pageStart, visibleEnd)
        } else {
            emptyList()
        }
        val visible = if (visibleEnd > 0) {
            filteredItems.subList(0, visibleEnd)
        } else {
            emptyList()
        }
        val remaining = (totalFiltered - visibleEnd).coerceAtLeast(0)
        return PageSlice(
            newPageItems = newItems,
            visibleItems = visible,
            pageIndex = pageIndex,
            pageSize = pageSize,
            loadedPages = loadedPagesCount,
            totalFilteredCount = totalFiltered,
            totalRawCount = allItems.size,
            hasMore = remaining > 0,
            remainingCount = remaining,
            filterKey = activeFilterKey
        )
    }
}
