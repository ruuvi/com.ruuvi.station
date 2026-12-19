package com.ruuvi.station.history

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlin.math.max
import kotlin.math.min

typealias HistoryDecode = (HistoryReading) -> Map<String, Double>
typealias HistoryLocalLoad = suspend (HistoryWindow, String?) -> HistoryLocalPage<HistoryValues>

/** What a graph draws and where its archive lives; [decoderKey] names how readings become values. */
data class HistoryRequest(val sensor: String, val window: HistoryWindow, val metrics: List<String>, val scope: String, val decoderKey: String)

class HistoryStream(private val cache: HistoryPageCache, private val load: suspend (HistoryQuery) -> HistoryPage,
                    private val clock: () -> Long = System::currentTimeMillis,
                    private val settleSeconds: Long = HistoryRefresh.SETTLE_SECONDS,
                    /** Throws once the caller may no longer store this history; asked at every write. */
                    private val permit: () -> Unit = {}) {
    private suspend fun loadObserved(query: HistoryQuery): HistoryPage {
        val started = clock()
        val page = load(query)
        return if (page.observedAtMillis == null) page.copy(observedAtMillis = started) else page
    }

    /** Save only the part of a checked range old enough that late readings have arrived. */
    private suspend fun persist(page: HistoryPage, query: HistoryQuery, checked: HistoryWindow, scope: String,
                                decoderKey: String? = null, values: List<Map<String, Double>>? = null) {
        val now = requireNotNull(page.observedAtMillis)
        val upper = min(checked.until, now / 1000 - settleSeconds)
        if (upper < checked.since) return
        if (upper == checked.until) { cache.save(page, query, checked, scope, now, HistoryPageCache.Decoded(decoderKey, values), permit); return }
        val keep = page.readings.indices.filter { page.readings[it].timestamp <= upper }
        cache.save(page.copy(readings = keep.map { page.readings[it] }), query, HistoryWindow(checked.since, upper),
            scope, now, HistoryPageCache.Decoded(decoderKey, values?.let { all -> keep.map { all[it] } }), permit)
    }

    fun snapshots(request: HistoryRequest, refresh: HistoryRefresh?, local: HistoryLocalLoad, decode: HistoryDecode): Flow<HistoryProgress> =
        snapshots(request, refresh, local, decode, null)

    fun snapshots(request: HistoryRequest, refresh: HistoryRefresh?, local: HistoryLocalLoad, decode: HistoryDecode,
                  previewKey: String?, initialLocal: (suspend () -> HistoryPlot?)? = null): Flow<HistoryProgress> = flow {
        val savedPreview = previewKey?.takeUnless { refresh?.cacheOnly == true || (refresh?.renderPoints ?: 400) > 400 }
            ?.let { cache.previews.read(request.scope, request.sensor, it, request.window) }
        savedPreview?.let { emit(HistoryProgress(it, 0f, 0, 0, preview = true)) }
        Snapshots(request, refresh, local, decode, savedPreview, this).emitAll(previewKey, initialLocal)
    }.historyFlowOn(Dispatchers.IO)

    /** One collection of [snapshots] after its saved preview: the state its steps share. */
    private inner class Snapshots(private val request: HistoryRequest, private val refresh: HistoryRefresh?,
                                  local: HistoryLocalLoad, decode: HistoryDecode,
                                  private val savedPreview: HistoryPlot?, private val out: FlowCollector<HistoryProgress>) {
        private val window = request.window
        private val now = clock()
        private val split = now / 1000 - 86400
        private val previewing = savedPreview == null && refresh?.cacheOnly != true && refresh?.networkSince == null
        private var localPreview: HistoryPlot? = null
        private val run = Run(request.sensor, window, request.metrics, split, local, decode, refresh?.renderPoints ?: 400)
        // Archive that is asked for again stays drawn from [recent] until the answer arrives,
        // and never enters [run], whose coverage decides what is requested and saved.
        private val recheck = refresh?.takeIf { it.networkSince == null && it.since <= window.until }
        private val recent = recheck?.let { Run(request.sensor, window, request.metrics, split, local, decode, it.renderPoints) }
        private var lastPublish = 0L

        suspend fun emitAll(previewKey: String?, initialLocal: (suspend () -> HistoryPlot?)?) {
            val candidates = cache.candidates(request.scope, request.sensor, now)
            // Local readings also fill what the archive lacks: a partly downloaded window opened
            // offline, or the time since the last download. The index decides before any page is
            // read. A finished drawing context and a tail refresh of a drawn plot show no preview.
            val archived = HistoryRanges().also { all -> candidates.forEach { entry -> entry.window.intersect(window)?.let(all::insert) } }
            if (previewing && archived.missing(window).isNotEmpty()) localPreview = loadLocal(initialLocal)
            localPreview?.let { out.emit(HistoryProgress(it, 0f, 0, 0)) }
            for (entry in candidates) {
                currentCoroutineContext().ensureActive()
                replay(entry)
            }
            // An entry whose file is gone covered nothing after all.
            if (previewing && archived.missing(window).isEmpty() && loaded().missing(window).isNotEmpty()) localPreview = loadLocal(initialLocal)
            publish(force = true)
            download()
            savePreview(previewKey)
            publish(force = true, complete = true)
        }
        private suspend fun loadLocal(initialLocal: (suspend () -> HistoryPlot?)?) =
            HistoryDiagnostics.measure("local_preview") { initialLocal?.invoke() }
        private fun loaded() = run.combinedCoverage().also { all -> recent?.combinedCoverage()?.ranges?.forEach(all::insert) }
        private suspend fun publish(force: Boolean = false, complete: Boolean = false) {
            if (!force && clock() - lastPublish < 250) return
            lastPublish = clock()
            var update = run.progress(complete)
            if (recent != null && recent.cachedPages > 0) update = update.copy(plot = update.plot.withLocalPreview(recent.progress(false).plot))
            localPreview?.let { update = update.copy(plot = update.plot.withLocalPreview(it)) }
            // Conflation must never replace the ready preview with a half-rebuilt graph.
            out.emit(if (savedPreview != null && !complete) update.copy(plot = savedPreview, preview = true) else update)
        }
        private suspend fun replay(entry: HistoryPageCache.Entry) {
            // A downloaded second remains available when it ages past the 24-hour split.
            val range = entry.window.intersect(window) ?: return
            val missing = loaded().missing(range)
            if (missing.isEmpty()) return
            val stale = recheck?.takeIf { entry.created < it.startedMillis }?.since
            if (stale == null && run.cloudOnly(missing)) {
                replaySummary(entry, missing)
                return
            }
            val cached = cache.read(entry, request.sensor) ?: return
            val prepared = cached.values.takeIf { cached.decoderKey == request.decoderKey }
            val values = run.include(cached.page, if (stale == null) missing else before(missing, stale), entry.mode, prepared)
            run.cachedPages++
            if (stale != null && recent != null && missing.any { it.until >= stale }) {
                recent.include(cached.page, from(missing, stale), entry.mode, values)
                recent.cachedPages++
            }
            publish()
        }
        private suspend fun replaySummary(entry: HistoryPageCache.Entry, ranges: List<HistoryWindow>) {
            // Calibration, metrics, the drawing grid and clipped coverage all belong to
            // this key. Expiry/compaction replaces the immutable page ID; missing or changed
            // files invalidate the summary. Local readings are probed before every reuse.
            val key = "${request.decoderKey}|${run.summaryKey}|$ranges"
            val prepared = cache.summary(entry, key) ?: run {
                val cached = cache.read(entry, request.sensor) ?: return
                run.summarize(cached.page, ranges, cached.values.takeIf { cached.decoderKey == request.decoderKey })
                    .also { cache.rememberSummary(entry, key, it, permit) }
            }
            run.include(prepared, ranges, entry.mode)
            run.cachedPages++
            publish()
        }
        private fun before(ranges: List<HistoryWindow>, stale: Long) = ranges.mapNotNull {
            if (it.since < stale) HistoryWindow(it.since, min(it.until, stale - 1)) else null }
        private fun from(ranges: List<HistoryWindow>, stale: Long) = ranges.mapNotNull {
            if (it.until >= stale) HistoryWindow(max(it.since, stale), it.until) else null }
        private suspend fun download() {
            val loader = HistoryPageLoader(::loadObserved)
            val stored = run.combinedCoverage()
            val requests = (if (refresh?.cacheOnly == true) emptyList() else HistoryMode.entries).flatMap { mode ->
                val lane = run.lane(mode)
                val lower = lane?.let { max(it.since, refresh?.networkSince ?: it.since) }
                if (lane == null || lower == null || lower > lane.until) emptyList()
                else stored.missing(HistoryWindow(lower, lane.until)).asReversed().map { HistoryQuery(request.sensor, it, mode) }
            }
            run.networkTotal = requests.sumOf { it.window.seconds }
            for (next in requests) {
                run.downloading = true
                publish(force = true)
                loader.pages(next) { page, query, checked -> store(page, query, checked) }
            }
        }
        private suspend fun store(page: HistoryPage, query: HistoryQuery, checked: HistoryWindow) {
            val values = run.include(page, listOf(checked), query.mode, null)
            run.networkPages++; run.networkCovered += checked.seconds
            HistoryDiagnostics.measure("archive_write") { persist(page, query, checked, request.scope, request.decoderKey, values) }
            publish(force = run.networkPages == 1)
        }
        private suspend fun savePreview(previewKey: String?) {
            if (previewKey != null && refresh?.cacheOnly != true && (refresh?.renderPoints ?: 400) == 400) cache.previews.save(request.scope, request.sensor, previewKey, run.progress(true).plot, permit)
        }
    }

    private class Run(val sensor: String, val window: HistoryWindow, metrics: List<String>, val split: Long,
                      val local: HistoryLocalLoad, val decode: HistoryDecode, private val renderPoints: Int) {
        val coverage = HistoryMode.entries.associateWith { HistoryRanges() }
        private val summary = HistorySampler(window, metrics, renderPoints)
        var cachedPages = 0; var networkPages = 0
        var downloading = false
        var networkTotal = 0L; var networkCovered = 0L
        fun combinedCoverage() = HistoryRanges().also { all -> coverage.values.flatMap { it.ranges }.forEach(all::insert) }
        fun lane(mode: HistoryMode): HistoryWindow? = laneOf(window, split, mode)
        val summaryKey get() = summary.summaryKey
        suspend fun cloudOnly(ranges: List<HistoryWindow>): Boolean {
            for (range in ranges) {
                val page = local(range, null)
                if (page.rows.isNotEmpty() || page.next != null) return false
            }
            return true
        }
        fun include(prepared: HistorySampler.Summary, ranges: List<HistoryWindow>, mode: HistoryMode) {
            prepared.addTo(summary)
            ranges.forEach(coverage.getValue(mode)::insert)
        }
        suspend fun summarize(page: HistoryPage, ranges: List<HistoryWindow>, prepared: List<Map<String, Double>>?): HistorySampler.Summary {
            val values = decoded(page, prepared)
            val part = HistorySampler(window, summaryMetrics, renderPoints)
            for (range in ranges) part.addPage(page.readings.mapIndexedNotNull { index, row ->
                if (row.timestamp in range) HistoryValues(row.timestamp, values[index]) else null
            })
            return part.snapshot()
        }
        private val summaryMetrics = metrics
        private suspend fun decoded(page: HistoryPage, prepared: List<Map<String, Double>>?) = prepared ?: HistoryDiagnostics.measure("decode") {
            page.readings.map { currentCoroutineContext().ensureActive(); decode(it) }
        }
        suspend fun include(page: HistoryPage, ranges: List<HistoryWindow>, mode: HistoryMode,
                            prepared: List<Map<String, Double>>?): List<Map<String, Double>> {
            val values = decoded(page, prepared)
            for (range in ranges) {
                val rows = page.readings.mapIndexedNotNull { index, row ->
                    if (row.timestamp in range) HistoryValues(row.timestamp, values[index]) else null
                }
                HistoryDiagnostics.measure("local_merge") {
                    HistoryLocalMerger.merge(rows, range, { it.timestamp }, local) { summary.addPage(it) }
                }
                coverage.getValue(mode).insert(range)
            }
            return values
        }
        fun progress(complete: Boolean): HistoryProgress {
            val combined = combinedCoverage()
            val fraction = if (complete) 1f else if (networkTotal > 0)
                (networkCovered.toDouble() / networkTotal).coerceIn(0.0, 1.0).toFloat() else 0f
            return HistoryProgress(summary.plot(combined.ranges, complete).copy(
                statisticsPartial = complete && combined.missing(window).isNotEmpty()), fraction, networkPages, cachedPages, downloading && !complete)
        }
    }

    /** Backpressured traversal for export. No producer queue and at most one raw page in memory. */
    suspend fun read(sensor: String, window: HistoryWindow, scope: String, refresh: HistoryRefresh?,
                     consume: suspend (HistoryPage, HistoryWindow) -> Unit): Boolean =
        Reader(sensor, scope, refresh, consume).read(window)

    /** One [read]: the reusable archive and the position in the lane being traversed. */
    private inner class Reader(private val sensor: String, private val scope: String, private val refresh: HistoryRefresh?,
                               private val consume: suspend (HistoryPage, HistoryWindow) -> Unit) {
        private val now = clock()
        private val split = now / 1000 - 86400
        private val loader = HistoryPageLoader(::loadObserved)
        private var reusable = emptyList<Pair<HistoryPageCache.Entry, Long>>()
        private var cursor = 0L
        private val checkedCoverage = HistoryRanges()

        private suspend fun candidates() = cache.candidates(scope, sensor, now).mapNotNull { entry ->
            val upper = if (refresh != null && entry.created < refresh.startedMillis) min(entry.upper, refresh.since - 1) else entry.upper
            if (upper >= entry.lower) entry to upper else null
        }
        suspend fun read(window: HistoryWindow): Boolean {
            reusable = candidates()
            for (mode in HistoryMode.entries) {
                val lane = laneOf(window, split, mode) ?: continue
                cursor = lane.until
                while (cursor >= lane.since) {
                    currentCoroutineContext().ensureActive()
                    step(mode, lane.since)
                }
            }
            return checkedCoverage.missing(window).isEmpty()
        }
        private suspend fun step(mode: HistoryMode, lower: Long) {
            val matching = reusable.filter { it.second >= lower && it.first.lower <= cursor }
            val index = matching.indexOfFirst { cursor in it.first.lower..it.second }
            if (index >= 0) replay(matching, index, lower) else download(matching, mode, lower)
        }
        private suspend fun replay(matching: List<Pair<HistoryPageCache.Entry, Long>>, index: Int, lower: Long) {
            val entry = matching[index].first
            val cached = cache.read(entry, sensor)
            if (cached == null) { reusable = candidates(); return }
            val newerBoundary = matching.take(index).filter { it.second < cursor }.maxOfOrNull { it.second + 1 } ?: lower
            val start = max(max(lower, entry.lower), newerBoundary)
            val checked = HistoryWindow(start, cursor)
            consume(HistoryPage(sensor, cached.page.readings.filter { it.timestamp in checked }), checked)
            checkedCoverage.insert(checked)
            cursor = start - 1
        }
        private suspend fun download(matching: List<Pair<HistoryPageCache.Entry, Long>>, mode: HistoryMode, lower: Long) {
            val start = max(lower, (matching.maxOfOrNull { it.second } ?: (lower - 1)) + 1)
            val query = HistoryQuery(sensor, HistoryWindow(start, cursor), mode)
            val page = loader.next(query)
            val upper = min(cursor, page.checkedUntil ?: cursor)
            if (upper < start) { cursor = start - 1; return }
            val checked = HistoryWindow(page.readings.lastOrNull()?.timestamp ?: start, upper)
            persist(page, query, checked, scope)
            reusable = candidates()
            consume(page, checked); checkedCoverage.insert(checked); cursor = checked.since - 1
        }
    }
}

/** The part of [window] that [mode] serves: dense after the 24-hour [split], sparse up to it. */
private fun laneOf(window: HistoryWindow, split: Long, mode: HistoryMode): HistoryWindow? {
    val lower = if (mode == HistoryMode.DENSE) max(window.since, split + 1) else window.since
    val upper = if (mode == HistoryMode.SPARSE) min(window.until, split) else window.until
    return if (lower <= upper) HistoryWindow(lower, upper) else null
}

/** Drain the latest cached plot before reporting a producer failure. Ordinary flowOn
 * cancels its channel on failure and can discard that plot while the UI is busy. */
internal fun Flow<HistoryProgress>.historyFlowOn(dispatcher: CoroutineDispatcher): Flow<HistoryProgress> = flow {
    var failure: Throwable? = null
    this@historyFlowOn.catch { error ->
        currentCoroutineContext().ensureActive()
        failure = error
    }.flowOn(dispatcher).buffer(Channel.CONFLATED).collect { emit(it) }
    failure?.let { throw it }
}
