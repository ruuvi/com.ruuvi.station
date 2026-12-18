package com.ruuvi.station.history

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class HistoryQATest {
    @get:Rule val folder = TemporaryFolder()
    private val sensor = "FA:00:00:00:00:01"
    private val window = HistoryWindow(100, 1000)

    @Test fun `returning from an old zoom resumes only a delta refresh of the rolling overview`() = runTest {
        var now = 1_000_000_000L
        val full = HistoryWindow(now / 1000 - 864000, now / 1000)
        val controller = HistoryController(this, clock = { now })
        val policies = mutableListOf<HistoryRefresh>()
        try {
            controller.start(sensor, "rolling", full) { range, policy -> flow {
                if (policy.renderPoints > 400) return@flow // Drawing cache, not a foreground request.

                policies += policy
                emit(HistoryProgress(HistoryPlot(range, coverage = listOf(range), complete = true), 1f, 0, 0))
            } }
            runCurrent(); controller.move(full.since.toDouble(), (full.since+3600).toDouble())
            advanceTimeBy(201); runCurrent(); assertEquals(2, policies.size)
            now += 600_000
            controller.move(full.since.toDouble(), full.until.toDouble()); runCurrent()
            assertEquals("Cached zoom-out makes no immediate request", 2, policies.size)
            now += 60_000; advanceTimeBy(60001); runCurrent()
            assertEquals("Rolling history must resume refreshing", 3, policies.size)
            assertEquals(full.until + 1 - 2 * HistoryRefresh.SETTLE_SECONDS, policies.last().networkSince)
            assertNull(controller.state.value.progress)
        } finally { controller.stop() }
    }

    @Test fun `only the first overview load of an opened graph rechecks the last archived hour`() = runTest {
        var now = 1_000_000_000L
        val full = HistoryWindow(now / 1000 - 864000, now / 1000)
        val controller = HistoryController(this, clock = { now })
        val policies = mutableListOf<HistoryRefresh>()
        var offline = true
        fun open() = controller.start(sensor, "rolling", full) { range, policy -> flow {
            policies += policy
            if (offline) throw java.io.IOException("offline")
            emit(HistoryProgress(HistoryPlot(range, mapOf("t" to listOf(HistorySample(range.until, 20.0, 0))),
                coverage = listOf(range), complete = true), 1f, 0, 0))
        } }
        fun rechecks(policy: HistoryRefresh) = policy.networkSince == null && policy.since != Long.MAX_VALUE
        try {
            open(); runCurrent()
            assertEquals(now / 1000 - HistoryRefresh.RECHECK_SECONDS, policies.single().since); assertTrue(rechecks(policies.single()))
            // A failed opening load has rechecked nothing yet: its retry still does.
            offline = false; now += 60_000; advanceTimeBy(60001); runCurrent()
            assertEquals(2, policies.size); assertTrue(rechecks(policies.last()))
            assertTrue(controller.state.value.overview!!.complete)
            // Zooming, its drawing contexts and the minute timer trust the archive.
            controller.move(full.since.toDouble(), (full.since + 3600).toDouble()); advanceTimeBy(1000); runCurrent()
            controller.move(full.since.toDouble(), full.until.toDouble()); runCurrent()
            now += 60_000; advanceTimeBy(60001); runCurrent()
            assertTrue(policies.size > 3); assertTrue(policies.drop(2).none(::rechecks))
            assertNotNull(policies.last().networkSince)
            // Leaving and returning opens the graph again.
            controller.stop(); val before = policies.size; open(); runCurrent()
            assertTrue(rechecks(policies[before]))
        } finally { controller.stop() }
    }

    @Test fun `a fixed historical window stays quiet after returning from zoom`() = runTest {
        var now = 1_000_000_000L
        val full = HistoryWindow(now / 1000 - 864000, now / 1000 - 3600)
        val controller = HistoryController(this, clock = { now })
        var calls = 0
        try {
            controller.start(sensor, "fixed", full, rolling = false) { range, drawingPolicy -> flow {
                if (drawingPolicy.renderPoints > 400) return@flow // Drawing cache, not a foreground request.

                calls++
                emit(HistoryProgress(HistoryPlot(range, coverage = listOf(range), complete = true), 1f, 0, 0))
            } }
            runCurrent(); controller.move(full.since.toDouble(), (full.since + 3600).toDouble())
            advanceTimeBy(201); runCurrent(); assertEquals(2, calls)
            now += 600_000
            controller.move(full.since.toDouble(), full.until.toDouble()); runCurrent()
            now += 60_000; advanceTimeBy(60001); runCurrent()
            assertEquals(2, calls)
            assertEquals(full, controller.state.value.visible)
        } finally { controller.stop() }
    }

    @Test fun `diagnostics contain categories and durations without private exception contents`() {
        val messages = mutableListOf<String>()
        val tree = object : timber.log.Timber.Tree() {
            override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
                assertNull(t); messages += message
            }
        }
        timber.log.Timber.plant(tree)
        try {
            try { HistoryDiagnostics.measure("decode") { throw java.io.IOException("private-payload-and-token") } }
            catch (_: java.io.IOException) { }
            assertEquals(2, messages.size)
            assertEquals("History failure stage=decode category=io", messages.first())
            assertTrue(messages.last().matches(Regex("History timing stage=decode elapsedMs=[0-9]+")))
            assertTrue(messages.none { it.contains("private") })
        } finally { timber.log.Timber.uproot(tree) }
    }

    @Test fun `existing local graph appears before a blocked first cloud response without claiming cloud coverage`() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        val cache = HistoryPageCache(folder.newFolder())
        val scope = HistoryPageCache.hash("synthetic-local-preview")
        val local: HistoryLocalLoad = { bounds, _ -> HistoryLocalPage(listOf(HistoryValues(500, mapOf("t" to 20.0))).filter { it.timestamp in bounds }, null) }
        val stream = HistoryStream(cache, { query ->
            entered.complete(Unit); gate.await()
            HistoryPage(sensor, listOf(HistoryReading(500, "00", null)).filter { it.timestamp in query.window })
        }, { 2000_000L })
        val updates = java.util.concurrent.CopyOnWriteArrayList<HistoryProgress>()
        val job = launch {
            stream.snapshots(HistoryRequest(sensor, window, listOf("t"), scope, "v"), null, local,
                { mapOf("t" to 30.0) }, null, { HistoryLocalPreview.load(window, listOf("t"), local) }).toList(updates)
        }
        try {
            withTimeout(5000) { entered.await() }
            withTimeout(5000) { while (updates.none { it.plot.samples["t"]?.isNotEmpty() == true }) delay(1) }
            val preview = updates.last()
            assertEquals(20.0, preview.plot.samples.getValue("t").single().value, 0.0)
            assertFalse(preview.plot.complete); assertTrue(preview.plot.statisticsPartial)
            assertTrue(cache.candidates(scope, sensor, 2000_000L).isEmpty())
            gate.complete(Unit); withTimeout(5000) { job.join() }
            val completed = updates.last().plot
            assertTrue(completed.complete); assertFalse(completed.statisticsPartial)
            assertEquals(30.0, completed.samples.getValue("t").single().value, 0.0)
            assertEquals(1L, completed.readings)
        } finally { gate.complete(Unit); job.cancelAndJoin() }
    }

    @Test fun `local preview is bounded and does not mark a full three year range ready`() = runTest {
        val bounds = HistoryWindow(0, 1096L * 86400)
        var pages = 0
        val preview = HistoryLocalPreview.load(bounds, listOf("t")) { _, _ ->
            val end = bounds.until - pages * 1500
            pages++
            HistoryLocalPage((0 until 1500).map { HistoryValues(end - it, mapOf("t" to it.toDouble())) }, "$pages")
        }!!
        assertEquals(16, pages); assertFalse(preview.complete); assertTrue(preview.statisticsPartial)
        assertTrue(preview.samples.getValue("t").size <= 400)
        assertNotEquals(listOf(bounds), preview.coverage)
    }

    @Test fun `background history yields to graph and resumes after cancellation with at most three active requests`() = runTest {
        val work = HistoryWorkCoordinator()
        val graph = launch { work.foreground { awaitCancellation() } }
        runCurrent()
        val gate = CompletableDeferred<Unit>(); var active = 0; var peak = 0; var completed = 0
        val jobs = List(12) { launch { work.background {
            active++; peak = maxOf(peak, active)
            try { gate.await(); completed++ } finally { active-- }
        } } }
        runCurrent(); assertEquals(0, active)
        graph.cancelAndJoin(); runCurrent(); assertEquals(3, active)
        gate.complete(Unit); jobs.joinAll()
        assertEquals(12, completed); assertEquals(3, peak)
        // Cancellation of a queued graph/background job must not leak a permit.
        work.foreground {
            val waiting = launch { work.background { fail("Background must wait") } }
            runCurrent(); waiting.cancelAndJoin()
        }
        work.background { assertEquals(0, active) }
    }

    @Test fun `switching sensor does not inherit errors or another sensor retry delay`() = runTest {
        val controller = HistoryController(this, clock = { testScheduler.currentTime + 2000_000L })
        try {
            controller.start(sensor, "a", window) { _, drawingPolicy -> flow {
                if (drawingPolicy.renderPoints > 400) return@flow // Drawing cache, not a foreground request.
 throw HistoryFailure.Http(503) } }
            runCurrent()
            assertTrue(controller.state.value.failureFor(sensor))
            assertFalse(controller.state.value.failureFor("other"))
            controller.start("other", "b", window) { _, drawingPolicy -> flow {
                if (drawingPolicy.renderPoints > 400) return@flow // Drawing cache, not a foreground request.

                emit(HistoryProgress(HistoryPlot(window, complete = true), 1f, 0, 0))
            } }
            runCurrent()
            assertTrue(controller.state.value.overview!!.complete)
            assertEquals(0L, controller.state.value.error)
        } finally { controller.stop() }
    }

    @Test fun `ready overview clears a failed detail and finer detail still loads afterward`() = runTest {
        val controller = HistoryController(this, clock = { 2000_000L })
        var failDetail = true; var calls = 0
        try {
            controller.start(sensor, "a", window) { range, drawingPolicy -> flow {
                if (drawingPolicy.renderPoints > 400) return@flow // Drawing cache, not a foreground request.

                calls++
                if (range != window && failDetail) throw HistoryFailure.Invalid()
                emit(HistoryProgress(HistoryPlot(range, complete = true), 1f, 0, 0))
            } }
            runCurrent(); controller.move(300.0, 400.0); advanceTimeBy(201); runCurrent()
            assertTrue(controller.state.value.failed)
            controller.move(100.0, 1000.0); runCurrent()
            assertFalse(controller.state.value.failed); assertEquals(0L, controller.state.value.error)
            assertEquals(2, calls)
            failDetail = false; controller.move(400.0, 500.0); advanceTimeBy(201); runCurrent()
            assertTrue(controller.state.value.detail!!.complete); assertEquals(3, calls)
        } finally { controller.stop() }
    }
}
