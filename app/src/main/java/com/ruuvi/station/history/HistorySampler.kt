package com.ruuvi.station.history

import kotlin.math.max
import kotlin.math.min

/** Port of iOS CloudHistorySampler: actual endpoints/extrema, raw statistics, true gap identity. */
class HistorySampler(private val window: HistoryWindow, private val metrics: List<String>, private val maximumPoints: Int = MAX_POINTS) {
    private data class Point(val time: Long, val value: Double)
    private data class Piece(val first: Point, var last: Point = first, var min: Double = first.value,
                             var max: Double = first.value, var area: Double = 0.0, var count: Int = 1) {
        fun add(point: Point) {
            area += (point.time - last.time).toDouble() * (last.value + point.value) / 2
            min = min(min, point.value); max = max(max, point.value); last = point; count++
        }
    }
    /** Where neighbouring readings are over an hour apart, and the points either side to draw. */
    private class Gaps(private val maximumEdges: Int, val ends: MutableList<Long> = mutableListOf(),
                       val edges: MutableList<Point> = mutableListOf()) {
        fun add(before: Point, after: Point) {
            if (after.time - before.time > 3600) {
                ends += after.time
                if (edges.size < maximumEdges) edges += listOf(before, after)
            }
        }
        fun copy() = Gaps(maximumEdges, ends.toMutableList(), edges.toMutableList())
    }
    private class Reduction(private val maximumPoints: Int) {
        val low = mutableMapOf<Long, Point>()
        val high = mutableMapOf<Long, Point>()
        var small: MutableList<Point>? = mutableListOf()
        val pieces = mutableListOf<Piece>()
        val gaps = Gaps(maximumPoints - 4)
        fun add(points: List<Point>, bucketSeconds: Long) {
            val first = points.firstOrNull() ?: return
            val piece = Piece(first)
            points.forEachIndexed { index, point ->
                if (index > 0) {
                    gaps.add(piece.last, point)
                    piece.add(point)
                }
                bucket(point, bucketSeconds)
                keepSmall(point)
            }
            pieces += piece
        }
        private fun bucket(point: Point, bucketSeconds: Long) {
            // A UTC grid stays fixed while a rolling window advances. Boundary pages are
            // clipped afresh; unchanged interior pages can reuse their exact reduction.
            val bin = point.time / bucketSeconds
            val oldLow = low[bin]; val oldHigh = high[bin]
            if (oldLow == null || point.value < oldLow.value || point.value == oldLow.value && point.time < oldLow.time) low[bin] = point
            if (oldHigh == null || point.value > oldHigh.value || point.value == oldHigh.value && point.time > oldHigh.time) high[bin] = point
        }
        fun merge(other: Reduction, bucketSeconds: Long) {
            (other.low.values + other.high.values).forEach { bucket(it, bucketSeconds) }
            if (other.small == null) small = null else other.small?.forEach(::keepSmall)
            pieces += other.pieces
            gaps.ends += other.gaps.ends
            gaps.edges += other.gaps.edges.take((maximumPoints - 4 - gaps.edges.size).coerceAtLeast(0))
        }
        fun weight() = low.size + high.size + (small?.size ?: 0) + pieces.size * 4 + gaps.ends.size + gaps.edges.size
        private fun keepSmall(point: Point) {
            small?.let { if (it.size < maximumPoints) it += point else small = null }
        }
        fun finish(): Pair<List<HistorySample>, HistoryStatistics>? {
            val ordered = pieces.sortedBy { it.first.time }
            val first = ordered.firstOrNull()?.first ?: return null
            val last = ordered.last().last
            val joined = gaps.copy()
            var area = 0.0; var minimum = Double.POSITIVE_INFINITY; var maximum = Double.NEGATIVE_INFINITY
            var previous: Point? = null
            for (piece in ordered) {
                previous?.let {
                    area += (piece.first.time - it.time).toDouble() * (it.value + piece.first.value) / 2
                    joined.add(it, piece.first)
                }
                area += piece.area; minimum = min(minimum, piece.min); maximum = max(maximum, piece.max)
                previous = piece.last
            }
            val retained = retained(first, last, joined)
            val ends = joined.ends.sorted()
            var segment = 0
            val samples = retained.sortedBy { it.time }.map {
                while (segment < ends.size && ends[segment] <= it.time) segment++
                HistorySample(it.time, it.value, segment)
            }
            val average = if (last.time > first.time) area / (last.time - first.time) else last.value
            return samples to HistoryStatistics(minimum, maximum, average)
        }
        private fun retained(first: Point, last: Point, gaps: Gaps): Collection<Point> {
            val extrema = low.values + high.values
            val retained = linkedMapOf<Long, Point>()
            val smallPoints: List<Point>? = small
            if (smallPoints != null) smallPoints.forEach { retained[it.time] = it }
            else {
                val byValue = compareBy<Point> { it.value }.thenBy { it.time }
                (listOf(first, last) + listOfNotNull(extrema.minWithOrNull(byValue), extrema.maxWithOrNull(byValue)))
                    .forEach { retained[it.time] = it }
                if (gaps.ends.size * 2 < maximumPoints - 4) gaps.edges.forEach { retained[it.time] = it }
                val candidates = extrema.filter { !retained.containsKey(it.time) }.sortedBy { it.time }
                val capacity = min(maximumPoints - retained.size, candidates.size)
                repeat(capacity) { val point = candidates[it * candidates.size / capacity]; retained[point.time] = point }
            }
            return retained.values
        }
    }
    private val pointLimit = maximumPoints.coerceIn(400, 1200)
    private val bucketSeconds = kotlin.math.ceil(window.seconds.toDouble() / ((pointLimit - 2) / 2)).toLong().coerceAtLeast(1)
    internal val summaryKey = "$bucketSeconds|$pointLimit|${metrics.sorted().joinToString()}"
    private val reductions = metrics.associateWith { Reduction(pointLimit) }
    /** Immutable page reduction: true extrema, integrals, endpoints and gaps, not every raw row. */
    internal class Summary(val key: String, val weight: Int, private val append: (HistorySampler) -> Unit) {
        fun addTo(target: HistorySampler) { require(key == target.summaryKey); append(target) }
    }
    internal fun snapshot(): Summary {
        val count = readings
        val interval = bucketSeconds
        val saved = reductions.mapValues { (_, reduction) -> Reduction(pointLimit).also { it.merge(reduction, interval) } }
        return Summary(summaryKey, saved.values.sumOf { it.weight() }) { target ->
            saved.forEach { (metric, reduction) -> target.reductions.getValue(metric).merge(reduction, interval) }
            target.readings += count
        }
    }
    var readings = 0L; private set
    fun addPage(rows: List<HistoryValues>) {
        val ordered = rows.filter { it.timestamp in window }.sortedBy { it.timestamp }
        readings += ordered.size
        metrics.forEach { metric ->
            reductions.getValue(metric).add(ordered.mapNotNull { row ->
                row.values[metric]?.takeIf { it.isFinite() }?.let { Point(row.timestamp, it) }
            }, bucketSeconds)
        }
    }
    fun plot(coverage: List<HistoryWindow>, complete: Boolean): HistoryPlot {
        val finished = reductions.mapNotNull { (metric, reduction) -> reduction.finish()?.let { metric to it } }.toMap()
        return HistoryPlot(window, finished.mapValues { it.value.first }, finished.mapValues { it.value.second }, coverage, complete, readings)
    }
    companion object { const val MAX_POINTS = 400 }
}
