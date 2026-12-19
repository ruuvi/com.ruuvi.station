package com.ruuvi.station.history

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

data class HistoryLocalPage<T>(val rows: List<T>, val next: String?)

/** Descending keyset merge. Cloud wins same-second ties; local-only seconds remain. */
object HistoryLocalMerger {
    suspend fun <T> merge(cloud: List<T>, window: HistoryWindow, timestamp: (T) -> Long,
                         local: suspend (HistoryWindow, String?) -> HistoryLocalPage<T>,
                         consume: suspend (List<T>) -> Unit) {
        val rows = MergedRows(cloud.sortedByDescending(timestamp), window, timestamp, local, local(window, null))
        var last: Long? = null
        var buffer = ArrayList<T>(HistoryQuery.PAGE_SIZE)
        while (rows.advance()) {
            val row = rows.take()
            if (last == timestamp(row)) continue
            last = timestamp(row); buffer += row
            if (buffer.size == HistoryQuery.PAGE_SIZE) { consume(buffer); buffer = ArrayList(HistoryQuery.PAGE_SIZE) }
        }
        if (buffer.isNotEmpty()) consume(buffer)
    }
}

/** Both descending sources as one sequence, same-second ties still in it. */
private class MergedRows<T>(private val cloud: List<T>, private val window: HistoryWindow, private val timestamp: (T) -> Long,
                            private val local: suspend (HistoryWindow, String?) -> HistoryLocalPage<T>,
                            private var page: HistoryLocalPage<T>) {
    private var ci = 0; private var li = 0
    private var cursor: String? = null
    private var previousLocal = window.until
    /** Opens the local page holding the next local row. False once both sources are spent. */
    suspend fun advance(): Boolean {
        while (true) {
            currentCoroutineContext().ensureActive()
            validate()
            val next = page.next
            if (li < page.rows.size || next == null) break
            if (next == cursor) throw HistoryFailure.Invalid()
            cursor = next; page = local(window, next); li = 0
        }
        return li < page.rows.size || ci < cloud.size
    }
    private fun validate() {
        if (page.rows.size > HistoryQuery.PAGE_SIZE || page.next != null && page.rows.isEmpty()) throw HistoryFailure.Invalid()
    }
    fun take(): T {
        if (li == page.rows.size) return cloud[ci++]
        val localRow = page.rows[li]
        val time = timestamp(localRow)
        if (time !in window || time > previousLocal) throw HistoryFailure.Invalid()
        if (ci < cloud.size && timestamp(cloud[ci]) >= time) return cloud[ci++]
        li++; previousLocal = time
        return localRow
    }
}
