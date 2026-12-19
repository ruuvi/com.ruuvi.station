package com.ruuvi.station.history

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import java.io.IOException
import kotlin.math.ceil
import kotlin.math.floor

/** UI-thread state owner; page production, decoding and storage remain on IO. */
class HistoryController(private val scope: CoroutineScope, private val previews: HistoryPreviewStore? = null,
                        private val onClockChanged: () -> Unit = {}, private val clock: () -> Long = System::currentTimeMillis) {
    data class State(val sensor: String? = null, val overview: HistoryPlot? = null, val detail: HistoryPlot? = null,
                     val visible: HistoryWindow? = null, val progress: Float? = null,
                     val error: Long = 0, val lostAccess: Boolean = false,
                     val moving: Boolean = false,
                     val failed: Boolean = false,
                     val retainedStatistics: Map<String, HistoryStatistics> = emptyMap(),
                     val contexts: List<HistoryPlot> = emptyList()) {
        fun failureFor(id: String) = sensor == id && error > 0 && progress == null
        val timeline get() = overview?.window
        val zoomed get() = visible != null && visible != timeline
        fun statistics(metric: String): HistoryStatistics? {
            val selected = if (zoomed) detail?.takeIf { it.window == visible } else overview
            return selected?.takeIf { it.complete && !it.statisticsPartial }?.statistics?.get(metric)
        }
        fun statisticsDisplay(metric: String): HistoryStatisticsDisplay {
            val selected = if (zoomed) detail?.takeIf { it.window == visible } else overview
            val current = selected?.statistics?.get(metric)
            val covered = selected?.let { plot -> HistoryRanges().also { ranges ->
                plot.coverage.forEach(ranges::insert)
            }.missing(plot.window).isEmpty() } == true
            val phase = when {
                moving -> HistoryStatisticsPhase.UPDATING
                (failed || error > 0) && progress == null -> HistoryStatisticsPhase.FAILED
                selected?.statisticsPartial == true -> HistoryStatisticsPhase.PARTIAL
                selected?.complete == true || covered -> HistoryStatisticsPhase.READY
                current != null -> HistoryStatisticsPhase.PARTIAL
                else -> HistoryStatisticsPhase.UPDATING
            }
            val values = if (phase == HistoryStatisticsPhase.READY) current
                else if (moving) retainedStatistics[metric] else current ?: retainedStatistics[metric]
            return HistoryStatisticsDisplay(values, phase)
        }
        /** Raw overview/detail samples describe the same line; request seams are not gaps. */
        fun groups(metric: String): List<List<HistorySample>> {
            val overview = overview ?: return emptyList()
            val plots = (listOf(overview) + (if (zoomed) contexts else emptyList()) + listOfNotNull(detail)).sortedByDescending { it.window.seconds }
            // A context kept from before the rolling overview advanced starts before it. Only the
            // overview's span is drawn, and coverage joined beyond it no longer fits one window.
            return HistoryStitch(plots, overview.window, metric).groups()
        }
    }
    /** Where a saved preview of the graph is kept, and whether the drawn plot outlives a restart. */
    data class Preview(val scope: String? = null, val key: String? = null, val preserve: Boolean = false)
    private val mutable = MutableStateFlow(State())
    val state: StateFlow<State> = mutable
    private var generation = 0L
    private var runId = 0L
    private var task: Job? = null
    private var timer: Job? = null
    private var activeGesture = false
    private var cleared = false
    private var pendingRefresh: Boolean? = null
    private var pendingPlot: Pair<HistoryPlot, Boolean>? = null
    private var runningWindow: HistoryWindow? = null
    private var identity: String? = null
    private var source: ((HistoryWindow, HistoryRefresh) -> Flow<HistoryProgress>)? = null
    private var refresh = HistoryRefresh.opening(clock())
    /** Until the opened graph's overview has loaded once: that load also rechecks recent archive. */
    private var reopening: HistoryRefresh? = null
    private var retryNotBefore = 0L
    private var rolling = true
    private var selectedWindow: HistoryWindow? = null
    private var contextTask: Job? = null
    private var contextId = 0L
    private var contextNetwork = false
    private var contextWindow: HistoryWindow? = null

    private fun padded(window: HistoryWindow): HistoryWindow {
        val timeline = mutable.value.timeline ?: return window
        val margin = minOf(window.seconds, 86400L)
        return HistoryWindow(maxOf(timeline.since, window.since - margin), minOf(timeline.until, window.until + margin))
    }

    /** Bounded drawing context; exact visible-window statistics still use detail.
     * During a gesture only local pages are prepared. Network look-ahead follows
     * the visible request and is cancelled as soon as the user moves again. */
    private fun prepareContext(network: Boolean = false) {
        val state = mutable.value
        val visible = state.visible?.takeIf { state.zoomed } ?: return
        val window = padded(visible)
        val source = source ?: return
        if (network && unsettled(state, visible)) return
        if (state.contexts.any { covers(it, window) }) return
        if (contextTask != null) {
            if (!network || contextWindow == window && contextNetwork) return
            contextTask?.cancel()
        }
        val preparation = Preparation(source, window, network, generation, ++contextId)
        contextNetwork = network
        contextWindow = window
        contextTask = scope.launch { preparation.run() }
    }
    /** Network look-ahead waits for a resting graph whose visible detail has arrived with readings. */
    private fun unsettled(state: State, visible: HistoryWindow) = activeGesture || task != null || state.detail?.window != visible ||
        state.detail.complete != true || state.detail.samples.values.none { it.isNotEmpty() }
    private fun covers(plot: HistoryPlot, window: HistoryWindow) =
        plot.window.seconds <= window.seconds * 2 && plot.window.since <= window.since && plot.window.until >= window.until &&
            HistoryRanges().also { r -> plot.coverage.forEach(r::insert) }.missing(window).isEmpty()

    /** One preparation of drawing context; a newer one, or a stop, makes it stale. */
    private inner class Preparation(private val source: (HistoryWindow, HistoryRefresh) -> Flow<HistoryProgress>,
                                    private val window: HistoryWindow, private val network: Boolean,
                                    private val generation: Long, private val id: Long) {
        private fun current() = generation == this@HistoryController.generation && id == contextId
        suspend fun run() {
            try {
                if (!network) delay(80)
                source(window, refresh.copy(cacheOnly = !network, renderPoints = 1200)).collect { update ->
                    currentCoroutineContext().ensureActive()
                    if (current()) accept(update)
                }
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                if (current() && lostAccess(error)) {
                    val previous = mutable.value
                    stop(clear = true)
                    mutable.value = State(sensor = previous.sensor, error = previous.error + 1, lostAccess = true)
                }
                // Ordinary speculative failures never report an error or mark a window downloaded.
            } finally {
                if (current()) {
                    contextTask = null
                }
            }
        }
        private fun accept(update: HistoryProgress) {
            // Publish a coherent local preparation, not each file replay.
            if (!update.plot.complete) return
            val current = mutable.value
            if (!current.zoomed || update.plot.samples.values.none { it.isNotEmpty() }) return
            val retained = current.contexts.filterNot { it.window == window }.takeLast(1) + update.plot
            mutable.value = current.copy(contexts = retained)
        }
    }

    fun start(sensor: String, key: String, window: HistoryWindow, rolling: Boolean = true, preview: Preview = Preview(),
              source: (HistoryWindow, HistoryRefresh) -> Flow<HistoryProgress>) {
        selectedWindow = window
        if (identity == key && mutable.value.sensor == sensor && mutable.value.timeline != null) return
        val changedSensor = mutable.value.sensor != sensor
        val retained = if (preview.preserve && !changedSensor) mutable.value.overview?.takeIf {
            it.window.intersect(window) != null
        }?.let { it.copy(window = window, complete = false, statisticsPartial = true,
            samples = it.samples.mapValues { (_, rows) -> rows.filter { row -> row.timestamp in window } },
            coverage = it.coverage.mapNotNull { range -> range.intersect(window) }) } else null
        stop(clear = true)
        if (changedSensor) retryNotBefore = 0
        identity = key; this.source = source; this.rolling = rolling
        refresh = HistoryRefresh.opening(clock()); reopening = HistoryRefresh.browsing(clock())
        val saved = preview.scope?.let { previews?.peek(it, sensor, preview.key ?: key, window) } ?: retained
        mutable.value = State(sensor, saved ?: HistoryPlot(window), visible = window, progress = null,
            retainedStatistics = saved?.statistics.orEmpty())
        run(window, detail = false)
    }
    fun stop(clear: Boolean = false) {
        cleared = false
        generation++; runId++; contextTask?.cancel(); contextTask = null; contextWindow = null; task?.cancel(); task = null; timer?.cancel(); timer = null; activeGesture = false
        pendingPlot = null; pendingRefresh = null; runningWindow = null
        if (clear) { identity = null; source = null; mutable.value = State() }
        else { identity = null; mutable.value = mutable.value.copy(progress = null) }
    }
    /** Keep this graph open and empty until an explicit refresh or a new selection.
     * Join producers before removing their files so a late save cannot undo Clear. */
    suspend fun clear() {
        val previous = mutable.value
        val key = identity
        val jobs = listOfNotNull(task, contextTask, timer)
        stop()
        identity = key
        cleared = true
        mutable.value = State(sensor = previous.sensor,
            overview = previous.timeline?.let { HistoryPlot(it, complete = true) }, visible = previous.timeline)
        jobs.forEach { it.join() }
    }
    fun interaction(active: Boolean) {
        if (cleared) return
        if (activeGesture == active) return
        activeGesture = active
        if (active && contextNetwork) { contextTask?.cancel(); contextTask = null; contextWindow = null }
        mutable.value = mutable.value.copy(moving = active)
        if (!active) settle()
    }
    /** A finished gesture draws what arrived during it and loads what it left in view. */
    private fun settle() {
        pendingPlot?.let { (plot, detail) ->
            val state = mutable.value
            mutable.value = if (detail) state.copy(detail = plot) else state.copy(overview = plot,
                visible = if (state.zoomed) state.visible else plot.window)
        }
        pendingPlot = null
        pendingRefresh?.let { reportFailure ->
            pendingRefresh = null
            refresh(reportFailure = reportFailure)
            return
        }
        val state = mutable.value
        // Keep an unchanged in-flight request, including its producer and progress.
        if (task != null && runningWindow == state.visible) return
        resume(state)
        if (task == null && state.zoomed) prepareContext(network = true)
    }
    private fun resume(state: State) {
        if (state.zoomed) state.visible?.let { resumeDetail(state, it) }
        else if (state.overview?.complete != true) state.timeline?.let { run(it, false) }
        else { mutable.value = state.copy(progress = null); schedule() }
    }
    private fun resumeDetail(state: State, visible: HistoryWindow) {
        if (state.detail?.window != visible || state.detail.complete != true) run(visible, true) else schedule()
    }
    fun move(sinceSeconds: Double, untilSeconds: Double) {
        if (cleared) return
        val state = mutable.value; val timeline = state.timeline ?: return
        val window = clamped(state, timeline, sinceSeconds, untilSeconds) ?: return
        if (unchanged(state, window)) return
        runId++; task?.cancel(); task = null; runningWindow = null; pendingPlot = null
        if (contextNetwork) { contextTask?.cancel(); contextTask = null; contextWindow = null }
        mutable.value = state.copy(visible = window, detail = if (window == timeline) null else state.detail)
        if (window == timeline) { contextTask?.cancel(); contextTask = null; contextWindow = null }
        if (window != timeline) prepareContext()
        if (activeGesture) return
        show(state, window, timeline)
    }
    /** The requested view within the timeline; null when it is not a view. */
    private fun clamped(state: State, timeline: HistoryWindow, sinceSeconds: Double, untilSeconds: Double): HistoryWindow? {
        if (!sinceSeconds.isFinite() || !untilSeconds.isFinite()) return null
        // MPAndroidChart uses Float coordinates. Treat sub-pixel edge rounding as the same clamped view.
        val lower = floor(sinceSeconds).toLong().coerceIn(timeline.since, timeline.until)
        val upper = ceil(untilSeconds).toLong().coerceIn(timeline.since, timeline.until)
        if (lower >= upper) return null
        val tolerance = maxOf(1L, (timeline.seconds / 8_000_000))
        return if (lower - timeline.since <= tolerance && timeline.until - upper <= tolerance) timeline
            else state.visible?.takeIf { kotlin.math.abs(it.since - lower) <= tolerance && kotlin.math.abs(it.until - upper) <= tolerance }
                ?: HistoryWindow(lower, upper)
    }
    /** The view is already loading, or already drawn in full. */
    private fun unchanged(state: State, window: HistoryWindow) = state.visible == window &&
        (task != null || (if (window == state.timeline) state.overview else state.detail)?.complete == true)
    private fun show(state: State, window: HistoryWindow, timeline: HistoryWindow) {
        if (window == timeline && state.overview?.complete == true) { mutable.value = mutable.value.copy(progress = null, error = 0, failed = false); schedule() }
        else run(window, window != timeline)
    }
    fun refresh(silent: Boolean = false, reportFailure: Boolean = true) {
        if (cleared && silent) return
        cleared = false
        if (activeGesture) {
            if (!silent) pendingRefresh = pendingRefresh == true || reportFailure
            schedule()
            return
        }
        trimSelectionForRefresh()
        val state = mutable.value; var window = state.visible ?: return
        if (!state.zoomed && rolling && state.overview?.complete == true && clock() / 1000 - window.until >= 60) {
            val until = clock() / 1000
            window = HistoryWindow(maxOf(0, until - (window.until - window.since)), until)
            if (!silent) mutable.value = state.copy(overview = state.overview.copy(window = window, complete = false), visible = window)
        }
        run(window, state.zoomed, silent, reportFailure)
    }
    /** The allowance can advance while a custom range stays open. Apply it on refresh,
     * never on every poll or during a gesture, and retain the drawn line until replacement. */
    private fun trimSelectionForRefresh() {
        if (rolling) return
        val state = mutable.value
        val overview = state.overview ?: return
        val window = selectedWindow?.intersect(overview.window) ?: return
        if (window == overview.window) return
        mutable.value = state.copy(overview = overview.copy(window = window, statisticsPartial = true),
            visible = state.visible?.intersect(window) ?: window)
    }
    private fun run(window: HistoryWindow, detail: Boolean, silent: Boolean = false, reportFailure: Boolean = true) {
        if (activeGesture) return
        val source = source ?: return
        val load = Load(source, window, detail, silent, reportFailure)
        task?.cancel(); timer?.cancel()
        pendingPlot = null; runningWindow = window
        task = load.launch()
    }

    /** One load of a window: what it began from, and whether the drawn preview is still held. */
    private inner class Load(private val source: (HistoryWindow, HistoryRefresh) -> Flow<HistoryProgress>,
                             private val window: HistoryWindow, private val detail: Boolean,
                             private val silent: Boolean, private val reportFailure: Boolean) {
        private val previousPlot = if (detail) mutable.value.detail else mutable.value.overview
        private var holdingPreview = !detail && previousPlot?.samples?.values?.any { it.isNotEmpty() } == true
        /** The settled plot that a silent refresh adds to; null when the window loads in full. */
        private val base = previousPlot?.takeIf { silent && it.complete }
        // The tail starts before the unsettled margin, which is never served from the archive.
        // The archive's end follows the server clock, whose estimate may step back a second
        // with each response: a wider range costs nothing where the archive already reaches.
        private val policy = if (base != null) HistoryRefresh(base.window.until + 1, clock(),
            networkSince = maxOf(0, base.window.until + 1 - 2 * HistoryRefresh.SETTLE_SECONDS))
            else reopening?.takeUnless { detail } ?: refresh
        private var generation = 0L
        private var id = 0L

        /** Takes the next run number: every earlier load stops publishing. */
        fun launch(): Job {
            generation = this@HistoryController.generation; id = ++runId
            return scope.launch { execute() }
        }
        private fun current() = generation == this@HistoryController.generation && id == runId
        private suspend fun execute() {
            try {
                if (detail) delay(200)
                delay((retryNotBefore - clock()).coerceAtLeast(0))
                currentCoroutineContext().ensureActive()
                begin()
                source(window, policy).collect { update ->
                    currentCoroutineContext().ensureActive()
                    if (current()) accept(update)
                }
                currentCoroutineContext().ensureActive()
                if (current()) finish()
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                if (current()) fail(error)
            }
        }
        private fun begin() {
            if (!silent) mutable.value = mutable.value.copy(progress = null, error = if (reportFailure) 0 else mutable.value.error, failed = false)
        }
        private fun accept(update: HistoryProgress) {
            // A completed graph stays visible while a timer checks recent readings.
            // Cache replay is not a new user-initiated download/progress cycle.
            if (silent && !update.plot.complete) return
            if (held(update)) {
                mutable.value = mutable.value.copy(progress = if (update.downloading) update.fraction else null)
                return
            }
            draw(update)
        }
        /** True while the graph keeps what it shows and only the progress moves. */
        private fun held(update: HistoryProgress): Boolean {
            // Keep overview/previous detail intact until the settled window is prepared.
            if (detail && !update.plot.complete) return true
            if (!update.preview) return holdingPreview && !update.plot.complete
            if (holdingPreview) return true
            holdingPreview = true
            return false
        }
        private fun draw(update: HistoryProgress) {
            val previous = mutable.value
            val plot = if (base != null) update.plot.preservingLoadedHistory(base) else update.plot
            val old = settled(previous, plot)
            val progress = if (plot.complete || !update.downloading) null else update.fraction
            if (activeGesture) {
                pendingPlot = plot to detail
                mutable.value = old.copy(progress = progress)
            } else mutable.value = placed(old, plot, progress)
        }
        /** The state with its failure cleared, keeping earlier statistics until the plot has all of its own. */
        private fun settled(previous: State, plot: HistoryPlot): State {
            val retained = if (plot.complete && !plot.statisticsPartial) plot.statistics
                else previous.retainedStatistics + plot.statistics
            return previous.copy(retainedStatistics = retained, error = 0, failed = false)
        }
        private fun placed(old: State, plot: HistoryPlot, progress: Float?) = if (detail) old.copy(detail = plot, progress = progress)
            else old.copy(overview = plot, progress = progress, visible = if (old.zoomed) old.visible else plot.window)
        private fun finish() {
            task = null; runningWindow = null; schedule()
            if (detail) prepareContext(network = true) else reopening = null
        }
        private fun fail(error: Exception) {
            task = null
            if (error is HistoryFailure.ClockChanged) {
                runningWindow = null
                mutable.value = mutable.value.copy(progress = null)
                onClockChanged()
                return
            }
            HistoryDiagnostics.failure("graph", error)
            val lost = lostAccess(error)
            report(lost)
            val retry = retryAfter(error)
            if (!lost && retry != null && retry <= 86400000L) { retryNotBefore = clock() + retry; schedule(retry) }
        }
        private fun report(lost: Boolean) {
            val number = mutable.value.error + if (reportFailure && !silent || lost) 1 else 0
            mutable.value = if (lost) State(sensor = mutable.value.sensor, error = number, lostAccess = true) else mutable.value.copy(progress = null, error = number, failed = true)
        }
    }

    private fun schedule(delayMillis: Long = 60000) {
        timer?.cancel()
        val state = mutable.value
        val visible = state.visible ?: return
        // An old zoom stays quiet, but returning to the rolling overview must resume
        // tail updates even when its last completed window is now several minutes old.
        if (visible.until < clock() / 1000 - 300 && (!rolling || state.zoomed)) return
        timer = scope.launch {
            delay(delayMillis)
            if (mutable.value.overview?.complete == true) refresh = HistoryRefresh.live(clock())
            val current = mutable.value
            refresh(silent = (if (current.zoomed) current.detail else current.overview)?.complete == true, reportFailure = false)
        }
    }
}

private fun lostAccess(error: Exception) = error is HistoryFailure.Access || error is HistoryFailure.Http && error.status in listOf(401, 403)

/** How long to wait before asking again; null when asking again would not help. */
private fun retryAfter(error: Exception): Long? = when (error) {
    is HistoryFailure.Http -> if (error.status in listOf(408, 429, 500, 502, 503, 504)) maxOf(60000, error.retryAfterMillis ?: 60000) else null
    is IOException -> 60000L
    else -> null
}

/** One metric's samples from plots of the same readings, joined into the line drawn within [bounds]. */
private class HistoryStitch(private val plots: List<HistoryPlot>, private val bounds: HistoryWindow, private val metric: String) {
    private data class Located(val sample: HistorySample, val source: Int)
    private val coverage = HistoryRanges()
    private val empty = plots.flatMapIndexed { index, plot ->
        val populated = HistoryRanges()
        plot.samples[metric].orEmpty().groupBy { it.segment }.values.forEach {
            populated.insert(HistoryWindow(it.first().timestamp, it.last().timestamp))
        }
        val newer = HistoryRanges()
        plots.drop(index + 1).flatMap { it.coverage }.forEach(newer::insert)
        plot.coverage.flatMap(populated::missing).flatMap(newer::missing)
    }

    fun groups(): List<List<HistorySample>> {
        val points = points()
        // Sampling can put drawing vertices hours apart within a known continuous raw segment.
        // Do not classify those distances as missing readings at the detail boundary.
        val continuous = plots.flatMap { plot -> plot.samples[metric].orEmpty().groupBy { it.segment }.values.map {
            HistoryWindow(it.first().timestamp, it.last().timestamp)
        } }
        val groups = mutableListOf<MutableList<HistorySample>>()
        var previous: Located? = null
        var segment = 0
        for (point in points) {
            if (!joins(previous, point, continuous)) segment++
            // Keep real gap flags in the same dataset so the fork retains its exact
            // fill/alert/stem style. Only unknown downloaded coverage needs a new dataset.
            if (previous == null || coverage.missing(HistoryWindow(previous.sample.timestamp, point.sample.timestamp)).isNotEmpty()) {
                groups.add(mutableListOf())
            }
            // Segment numbers are local to each reduction; rebase them after stitching.
            groups.last().add(point.sample.copy(segment = segment))
            previous = point
        }
        return groups
    }
    /** Fills [coverage] and picks, for each second, the sample of the narrowest plot that covers it. */
    private fun points(): List<Located> {
        val points = mutableMapOf<Long, Located>()
        plots.forEachIndexed { source, plot ->
            plot.coverage.forEach { range -> range.intersect(bounds)?.let(coverage::insert) }
            plot.samples[metric].orEmpty().forEach { sample ->
                if (drawn(sample.timestamp, source)) {
                    // Detail wins equal timestamps, but never removes undownloaded overview context.
                    points[sample.timestamp] = Located(sample, source)
                }
            }
        }
        return points.values.sortedBy { it.sample.timestamp }
    }
    private fun drawn(time: Long, source: Int) = time in bounds && plots[source].coverage.any { time in it } &&
        plots.drop(source + 1).none { later -> later.coverage.any { time in it } }
    private fun joins(before: Located?, point: Located, continuous: List<HistoryWindow>): Boolean {
        if (before == null) return false
        val range = HistoryWindow(before.sample.timestamp, point.sample.timestamp)
        val contiguous = if (before.source == point.source) before.sample.segment == point.sample.segment
            else range.until - range.since <= 3600 || continuous.any {
                it.since <= range.since && it.until >= range.until
            }
        return contiguous && coverage.missing(range).isEmpty() && empty.none {
            minOf(it.until, range.until) - maxOf(it.since, range.since) >= 3600
        }
    }
}
