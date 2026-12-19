package com.ruuvi.station.history

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Local readings can draw immediately, but never prove that a cloud interval is downloaded. */
internal object HistoryLocalPreview {
    suspend fun load(window: HistoryWindow, metrics: List<String>, local: HistoryLocalLoad): HistoryPlot? {
        val sampler = HistorySampler(window, metrics)
        var cursor: String? = null
        var previousTimestamp: Long? = null
        var oldest = window.until
        var newest = window.since
        // Covers ten days at one reading/minute; denser databases remain bounded.
        for (pageNumber in 0 until 16) {
            currentCoroutineContext().ensureActive()
            val page = local(window, cursor)
            if (page.rows.size > HistoryQuery.PAGE_SIZE || page.next != null && page.rows.isEmpty()) throw HistoryFailure.Invalid()
            val unique = page.rows.distinctBy { it.timestamp }.filter { it.timestamp != previousTimestamp }
            page.rows.lastOrNull()?.let { previousTimestamp = it.timestamp }
            if (unique.any { it.timestamp !in window }) throw HistoryFailure.Invalid()
            sampler.addPage(unique)
            unique.forEach { oldest = minOf(oldest, it.timestamp); newest = maxOf(newest, it.timestamp) }
            if (page.next == null) break
            if (page.next == cursor) throw HistoryFailure.Invalid()
            cursor = page.next
        }
        if (sampler.readings == 0L) return null
        return sampler.plot(listOf(HistoryWindow(oldest, newest)), false).copy(statisticsPartial = true)
    }
}

/** Display-only merge. Request planning and export always use raw archive coverage instead. */
internal fun HistoryPlot.withLocalPreview(local: HistoryPlot): HistoryPlot {
    if (complete) return this
    val state = HistoryController.State(overview = local, detail = this)
    val ranges = HistoryRanges().also { result -> (local.coverage + coverage).forEach(result::insert) }
    val metrics = local.samples.keys + samples.keys
    return copy(samples = metrics.associateWith { metric -> reduceLiveSamples(state.groups(metric).flatten(), window) },
        statistics = if (statistics.isEmpty()) local.statistics else statistics,
        coverage = ranges.ranges, statisticsPartial = true)
}
