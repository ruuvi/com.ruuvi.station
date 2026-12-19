package com.ruuvi.station.graph

import com.github.mikephil.charting.charts.LineChart
import com.github.mikephil.charting.data.Entry
import com.github.mikephil.charting.data.GapEntry
import com.github.mikephil.charting.interfaces.datasets.ILineDataSet
import com.github.mikephil.charting.renderer.LineChartRenderer
import com.ruuvi.station.history.HistoryController
import com.ruuvi.station.history.HistorySample
import com.ruuvi.station.history.HistoryStatistics
import com.ruuvi.station.units.model.UnitType

/** A bounded graph model, separate from local sensor retention and raw export pages. */
data class HistoryChartData(
    val state: HistoryController.State,
    val metric: String,
    val groups: List<List<Entry>>,
    val onInteraction: (Boolean) -> Unit,
    val onViewport: (Double, Double) -> Unit,
) {
    fun statistics(): HistoryStatistics? = state.statistics(metric)
    fun statisticsDisplay() = state.statisticsDisplay(metric)
    fun settledBounds(): Pair<Double, Double>? {
        val selected = if (state.zoomed) state.detail?.takeIf { it.window == state.visible } else state.overview
        return if (!state.moving && selected?.complete == true && !selected.statisticsPartial) bounds() else null
    }

    fun visibleDrawingBounds(): Pair<Double, Double>? {
        val window = state.visible ?: state.timeline ?: return null
        val margin = if (state.zoomed) minOf(window.seconds, 86400L) else 0
        val origin = state.timeline?.since ?: return null
        val low = (window.since - margin - origin) * 1000.0
        val high = (window.until + margin - origin) * 1000.0
        var minimum = Double.POSITIVE_INFINITY
        var maximum = Double.NEGATIVE_INFINITY
        for (group in groups) for (entry in group) if (entry.x >= low && entry.x <= high && entry.y.isFinite()) {
            minimum = minOf(minimum, entry.y.toDouble()); maximum = maxOf(maximum, entry.y.toDouble())
        }
        return if (minimum.isFinite()) minimum to maximum else null
    }

    fun bounds(): Pair<Double, Double>? {
        // Only settled, fully prepared detail can change automatic Y bounds.
        // Explicit Y zoom is preserved separately by the chart wrapper.
        val detail = state.detail?.takeIf { state.zoomed && !state.moving && it.complete &&
            !it.statisticsPartial && it.window == state.visible }
        detail?.statistics?.get(metric)?.let { statistics ->
            val margin = minOf(detail.window.seconds, 86400L)
            val nearby = state.contexts.flatMap { it.samples[metric].orEmpty() }.filter {
                it.timestamp >= detail.window.since - margin && it.timestamp <= detail.window.until + margin
            }
            return minOf(statistics.minimum, nearby.minOfOrNull { it.value } ?: statistics.minimum) to
                maxOf(statistics.maximum, nearby.maxOfOrNull { it.value } ?: statistics.maximum)
        }
        val values = listOfNotNull(state.overview?.statistics?.get(metric), state.detail?.statistics?.get(metric))
        // Retained archive context can outlive raw cache pages. Keep its visible extrema
        // inside the Y axis even when the statistics are explicitly partial.
        val drawn = state.overview?.samples?.get(metric).orEmpty() + state.detail?.samples?.get(metric).orEmpty()
        val minimum = (values.map { it.minimum } + drawn.map { it.value }).minOrNull() ?: return null
        val maximum = (values.map { it.maximum } + drawn.map { it.value }).maxOrNull() ?: return null
        return minimum to maximum
    }
}

/** Keep the shipped fork's exact drawing, fills, alert intersections and gap stems/dots.
 * Only replace its distance-based gap classification with raw-reading segment identity.
 */
class HistoryLineChartRenderer(chart: LineChart) : LineChartRenderer(chart, chart.animator, chart.viewPortHandler) {
    // The chart survives lazy-list disposal; its rendered selection must survive too.
    internal var renderedHistory: HistoryChartData? = null
    internal var renderedStyle: Triple<Boolean, Pair<Double, Double>?, UnitType>? = null
    // Attached history datasets are immutable; new plots install a new renderer.
    // The fork rebuilds intersections on every draw. Reuse the finished geometry
    // until either the dataset or its alert limits change.
    private data class Prepared(val top: Float?, val bottom: Float?, val data: ILineDataSet)
    private val prepared = java.util.IdentityHashMap<ILineDataSet, Prepared>()
    override fun releaseBitmap() {
        prepared.clear()
        super.releaseBitmap()
    }
    override fun buildLineDataSetWithIntersections(data: ILineDataSet, top: Float?, bottom: Float?, maximumGap: Float): ILineDataSet {
        val cached = prepared[data]
        if (cached != null && cached.top == top && cached.bottom == bottom) return cached.data
        val original = (0 until data.entryCount).map { data.getEntryForIndex(it) }
        if (original.isEmpty() || original.any { it.data !is HistorySample })
            return super.buildLineDataSetWithIntersections(data, top, bottom, maximumGap)
        val built = super.buildLineDataSetWithIntersections(data, top, bottom, Float.MAX_VALUE)
        fun rawGap(index: Int): Boolean = index > 0 && index < original.size &&
            (original[index - 1].data as HistorySample).segment != (original[index].data as HistorySample).segment
        for (index in 0 until built.entryCount) {
            val entry = built.getEntryForIndex(index) as? GapEntry ?: continue
            val low = lowerBound(original, entry.x)
            val actual = low < original.size && original[low].x == entry.x
            entry.isGap = index == 0 || rawGap(low)
            entry.isSinglePoint = actual && (low == 0 || rawGap(low)) && (low == original.lastIndex || rawGap(low + 1))
        }
        if (prepared.size >= 16) prepared.clear()
        prepared[data] = Prepared(top, bottom, built)
        return built
    }
    private fun lowerBound(entries: List<Entry>, x: Float): Int {
        var low = 0; var high = entries.size
        while (low < high) {
            val middle = (low + high) / 2
            if (entries[middle].x < x) low = middle + 1 else high = middle
        }
        return low
    }

}

/** Never snap a synchronized marker across an unloaded gap into the first coverage group. */
internal fun historyHighlightDataSet(chart: LineChart, x: Float): Int? = chart.data?.dataSets
    ?.indexOfFirst { it.entryCount > 0 && x >= it.xMin && x <= it.xMax }?.takeIf { it >= 0 }
