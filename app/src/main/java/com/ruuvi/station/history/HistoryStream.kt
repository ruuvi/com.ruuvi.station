package com.ruuvi.station.history

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlin.math.max
import kotlin.math.min

typealias HistoryDecode = (HistoryReading) -> Map<String, Double>
typealias HistoryLocalLoad = suspend (HistoryWindow, String?) -> HistoryLocalPage<HistoryValues>

class HistoryStream(private val cache: HistoryPageCache, private val load: suspend (HistoryQuery) -> HistoryPage,
                    private val clock: () -> Long = System::currentTimeMillis,
                    private val settleSeconds: Long = HistoryRefresh.SETTLE_SECONDS,
                    /** Throws once the caller may no longer store this history; asked at every write. */
                    private val permit: () -> Unit = {}) {
    /** Save only the part of a checked range old enough that late readings have arrived. */
    private suspend fun persist(page: HistoryPage, query: HistoryQuery, checked: HistoryWindow, scope: String,
                                decoderKey: String? = null, values: List<Map<String, Double>>? = null) {
        val now = clock()
        val upper = min(checked.until, now / 1000 - settleSeconds)
        if (upper < checked.since) return
        if (upper == checked.until) { cache.save(page, query, checked, scope, now, decoderKey, values, permit); return }
        val keep = page.readings.indices.filter { page.readings[it].timestamp <= upper }
        cache.save(page.copy(readings = keep.map { page.readings[it] }), query, HistoryWindow(checked.since, upper),
            scope, now, decoderKey, values?.let { all -> keep.map { all[it] } }, permit)
    }

    fun snapshots(sensor: String, window: HistoryWindow, metrics: List<String>, scope: String, decoderKey: String,
                  refresh: HistoryRefresh?, local: HistoryLocalLoad, decode: HistoryDecode): Flow<HistoryProgress> =
        snapshots(sensor, window, metrics, scope, decoderKey, refresh, local, decode, null)

    fun snapshots(sensor: String, window: HistoryWindow, metrics: List<String>, scope: String, decoderKey: String,
                  refresh: HistoryRefresh?, local: HistoryLocalLoad, decode: HistoryDecode, previewKey: String?,
                  initialLocal: (suspend () -> HistoryPlot?)? = null): Flow<HistoryProgress> = flow {
        val savedPreview = previewKey?.takeUnless { refresh?.cacheOnly == true || (refresh?.renderPoints ?: 400) > 400 }?.let { cache.previews.read(scope, sensor, it, window) }
        savedPreview?.let { emit(HistoryProgress(it, 0f, 0, 0, preview = true)) }
        val now = clock(); val split = now / 1000 - 86400
        val candidates = cache.candidates(scope, sensor, now)
        // Local readings also fill what the archive lacks: a partly downloaded window opened
        // offline, or the time since the last download. The index decides before any page is
        // read. A finished drawing context and a tail refresh of a drawn plot show no preview.
        val archived = HistoryRanges().also { all -> candidates.forEach { entry -> entry.window.intersect(window)?.let(all::insert) } }
        val previewing = savedPreview == null && refresh?.cacheOnly != true && refresh?.networkSince == null
        suspend fun loadLocal() = HistoryDiagnostics.measure("local_preview") { initialLocal?.invoke() }
        var localPreview = if (previewing && archived.missing(window).isNotEmpty()) loadLocal() else null
        localPreview?.let { emit(HistoryProgress(it, 0f, 0, 0)) }
        val run = Run(sensor, window, metrics, split, local, decode, refresh?.renderPoints ?: 400)
        // Archive that is asked for again stays drawn from [recent] until the answer arrives,
        // and never enters [run], whose coverage decides what is requested and saved.
        val recheck = refresh?.takeIf { it.networkSince == null && it.since <= window.until }
        val recent = recheck?.let { Run(sensor, window, metrics, split, local, decode, it.renderPoints) }
        fun loaded() = run.combinedCoverage().also { all -> recent?.combinedCoverage()?.ranges?.forEach(all::insert) }
        var lastPublish = 0L
        suspend fun publish(force: Boolean = false, complete: Boolean = false) {
            if (!force && clock() - lastPublish < 250) return
            lastPublish = clock()
            var update = run.progress(complete)
            if (recent != null && recent.cachedPages > 0) update = update.copy(plot = update.plot.withLocalPreview(recent.progress(false).plot))
            localPreview?.let { update = update.copy(plot = update.plot.withLocalPreview(it)) }
            // Conflation must never replace the ready preview with a half-rebuilt graph.
            emit(if (savedPreview != null && !complete) update.copy(plot = savedPreview, preview = true) else update)
        }
        for (entry in candidates) {
            currentCoroutineContext().ensureActive()
            // A downloaded second remains available when it ages past the 24-hour split.
            val range = entry.window.intersect(window) ?: continue
            val missing = loaded().missing(range)
            if (missing.isEmpty()) continue
            val cached = cache.read(entry, sensor) ?: continue
            val prepared = cached.values.takeIf { cached.decoderKey == decoderKey }
            val stale = recheck?.takeIf { entry.created < it.startedMillis }?.since
            val values = run.include(cached.page, if (stale == null) missing else missing.mapNotNull {
                if (it.since < stale) HistoryWindow(it.since, min(it.until, stale - 1)) else null }, entry.mode, prepared)
            run.cachedPages++
            if (stale != null && recent != null && missing.any { it.until >= stale }) {
                recent.include(cached.page, missing.mapNotNull {
                    if (it.until >= stale) HistoryWindow(max(it.since, stale), it.until) else null }, entry.mode, values)
                recent.cachedPages++
            }
            publish()
        }
        // An entry whose file is gone covered nothing after all.
        if (previewing && archived.missing(window).isEmpty() && loaded().missing(window).isNotEmpty()) localPreview = loadLocal()
        publish(force = true)
        val loader = HistoryPageLoader(load)
        val stored = run.combinedCoverage()
        val requests = (if (refresh?.cacheOnly == true) emptyList() else HistoryMode.entries).flatMap { mode ->
            val lane = run.lane(mode)
            val lower = lane?.let { max(it.since, refresh?.networkSince ?: it.since) }
            if (lane == null || lower == null || lower > lane.until) emptyList()
            else stored.missing(HistoryWindow(lower, lane.until)).asReversed().map { HistoryQuery(sensor, it, mode) }
        }
        run.networkTotal = requests.sumOf { it.window.seconds }
        for (request in requests) {
            run.downloading = true
            publish(force = true)
            loader.pages(request) { page, query, checked ->
                val values = run.include(page, listOf(checked), query.mode, null)
                run.networkPages++; run.networkCovered += checked.seconds
                HistoryDiagnostics.measure("archive_write") { persist(page, query, checked, scope, decoderKey, values) }
                publish(force = run.networkPages == 1)
            }
        }
        if (previewKey != null && refresh?.cacheOnly != true && (refresh?.renderPoints ?: 400) == 400) cache.previews.save(scope, sensor, previewKey, run.progress(true).plot, permit)
        publish(force = true, complete = true)
    }.flowOn(Dispatchers.IO).buffer(Channel.CONFLATED)

    private class Run(val sensor: String, val window: HistoryWindow, metrics: List<String>, val split: Long,
                      val local: HistoryLocalLoad, val decode: HistoryDecode, renderPoints: Int) {
        val coverage = HistoryMode.entries.associateWith { HistoryRanges() }
        private val summary = HistorySampler(window, metrics, renderPoints)
        var cachedPages = 0; var networkPages = 0
        var downloading = false
        var networkTotal = 0L; var networkCovered = 0L
        fun combinedCoverage() = HistoryRanges().also { all -> coverage.values.flatMap { it.ranges }.forEach(all::insert) }
        fun lane(mode: HistoryMode): HistoryWindow? {
            val lower = if (mode == HistoryMode.DENSE) max(window.since, split + 1) else window.since
            val upper = if (mode == HistoryMode.SPARSE) min(window.until, split) else window.until
            return if (lower <= upper) HistoryWindow(lower, upper) else null
        }
        suspend fun include(page: HistoryPage, ranges: List<HistoryWindow>, mode: HistoryMode,
                            prepared: List<Map<String, Double>>?): List<Map<String, Double>> {
            val values = prepared ?: HistoryDiagnostics.measure("decode") {
                page.readings.map { currentCoroutineContext().ensureActive(); decode(it) }
            }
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
                     consume: suspend (HistoryPage, HistoryWindow) -> Unit) {
        val now = clock(); val split = now / 1000 - 86400
        suspend fun candidates() = cache.candidates(scope, sensor, now).mapNotNull { entry ->
            val upper = if (refresh != null && entry.created < refresh.startedMillis) min(entry.upper, refresh.since - 1) else entry.upper
            if (upper >= entry.lower) entry to upper else null
        }.toMutableList()
        var reusable = candidates()
        val loader = HistoryPageLoader(load)
        for (mode in HistoryMode.entries) {
            val lower = if (mode == HistoryMode.DENSE) max(window.since, split + 1) else window.since
            var cursor = if (mode == HistoryMode.SPARSE) min(window.until, split) else window.until
            while (cursor >= lower) {
                currentCoroutineContext().ensureActive()
                val matching = reusable.filter { it.second >= lower && it.first.lower <= cursor }
                val index = matching.indexOfFirst { cursor in it.first.lower..it.second }
                if (index >= 0) {
                    val entry = matching[index].first
                    val cached = cache.read(entry, sensor)
                    if (cached == null) { reusable = candidates(); continue }
                    val newerBoundary = matching.take(index).filter { it.second < cursor }.maxOfOrNull { it.second + 1 } ?: lower
                    val start = max(max(lower, entry.lower), newerBoundary)
                    val checked = HistoryWindow(start, cursor)
                    consume(HistoryPage(sensor, cached.page.readings.filter { it.timestamp in checked }), checked)
                    cursor = start - 1
                } else {
                    val start = max(lower, (matching.maxOfOrNull { it.second } ?: (lower - 1)) + 1)
                    val query = HistoryQuery(sensor, HistoryWindow(start, cursor), mode)
                    val page = loader.next(query)
                    val upper = min(cursor, page.checkedUntil ?: cursor)
                    if (upper < start) { cursor = start - 1; continue }
                    val checked = HistoryWindow(page.readings.lastOrNull()?.timestamp ?: start, upper)
                    persist(page, query, checked, scope)
                    reusable = candidates()
                    consume(page, checked); cursor = checked.since - 1
                }
            }
        }
    }
}
