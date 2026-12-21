package com.ruuvi.station.history

/** Timer updates may read only the new tail. An evicted raw archive must not erase the retained plot.
 * This load wins wherever it checked, which includes the unsettled overlap before the previous
 * window's end, so a reading that arrived late is drawn; the previous plot fills only the rest. */
fun HistoryPlot.preservingLoadedHistory(previous: HistoryPlot): HistoryPlot {
    if (!statisticsPartial) return this
    val combinedCoverage = HistoryRanges()
    (previous.coverage + coverage).mapNotNull { it.intersect(window) }.forEach(combinedCoverage::insert)
    val merged = (previous.samples.keys + samples.keys).associateWith { metric ->
        val old = previous.samples[metric].orEmpty().filter { row -> row.timestamp in window && coverage.none { row.timestamp in it } }
        val points = (old.map { it to false } + samples[metric].orEmpty().map { it to true }).sortedBy { it.first.timestamp }
        // Segment numbers are local to each plot: keep each plot's own breaks, and join the
        // two plots where their neighbouring readings are at most an hour apart.
        var segment = 0
        val stitched = points.mapIndexed { index, (sample, fresh) ->
            if (index > 0) {
                val (before, beforeFresh) = points[index - 1]
                val joins = if (beforeFresh == fresh) before.segment == sample.segment
                    else sample.timestamp - before.timestamp <= 3600
                if (!joins) segment++
            }
            sample.copy(segment = segment)
        }
        reduceLiveSamples(stitched, window)
    }
    return copy(samples = merged, coverage = combinedCoverage.ranges)
}

internal fun reduceLiveSamples(points: List<HistorySample>, window: HistoryWindow): List<HistorySample> {
    if (points.size <= HistorySampler.MAX_POINTS) return points
    val bins = (HistorySampler.MAX_POINTS - 2) / 2
    val selected = linkedMapOf<Long, HistorySample>()
    selected[points.first().timestamp] = points.first(); selected[points.last().timestamp] = points.last()
    points.groupBy { ((it.timestamp - window.since).toDouble() / window.seconds * bins).toInt().coerceIn(0, bins - 1) }
        .values.forEach { group ->
            val low = group.minBy { it.value }; val high = group.maxBy { it.value }
            selected[low.timestamp] = low; selected[high.timestamp] = high
        }
    return selected.values.sortedBy { it.timestamp }
}
