package com.ruuvi.station.history

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HistoryInteractionTest {
    private val window = HistoryWindow(100, 10000)
    private fun progress(range: HistoryWindow, complete: Boolean = false, fraction: Float = .25f) =
        HistoryProgress(HistoryPlot(range, mapOf("t" to listOf(HistorySample(range.until, 20.0, 0))),
            coverage = listOf(range), complete = complete), fraction, 1, 0, downloading = !complete)

    @Test fun `custom cutoff changes wait for refresh and gesture end without repeated downloads`() = runTest {
        val controller = HistoryController(this, clock = { 20000_000L })
        val requests = mutableListOf<HistoryWindow>()
        val source: (HistoryWindow, HistoryRefresh) -> kotlinx.coroutines.flow.Flow<HistoryProgress> = { range, _ -> flow {
            requests += range; emit(progress(range, true))
        } }
        controller.start("test", "custom", window, rolling = false, source = source)
        runCurrent()
        repeat(120) { controller.start("test", "custom", HistoryWindow(101L + it, window.until), rolling = false, source = source) }
        assertEquals(listOf(window), requests)
        assertEquals(window, controller.state.value.timeline)
        controller.interaction(true); controller.refresh(); runCurrent()
        assertEquals(window, controller.state.value.timeline)
        controller.interaction(false); runCurrent()
        val clipped = HistoryWindow(220, window.until)
        assertEquals(listOf(window, clipped), requests)
        assertEquals(clipped, controller.state.value.timeline)
        assertEquals(clipped, controller.state.value.visible)
        controller.stop()
    }

    @Test fun `authoritative empty detail breaks the older overview line`() {
        val bounds = HistoryWindow(0, 20000)
        val points = (0L..20000L step 60).map { HistorySample(it, 20.0, 0) }
        val overview = HistoryPlot(bounds, mapOf("t" to points), coverage = listOf(bounds), complete = true)
        val detailBounds = HistoryWindow(5000, 15000)
        val detail = HistoryPlot(detailBounds, emptyMap(), coverage = listOf(detailBounds), complete = true)
        val groups = HistoryController.State(overview = overview, detail = detail, visible = detailBounds).groups("t")
        val drawn = groups.flatten()
        val left = drawn.last { it.timestamp < 5000 }; val right = drawn.first { it.timestamp > 15000 }
        assertNotEquals(left.segment, right.segment)
        assertFalse(drawn.any { it.timestamp in detailBounds })
    }

    @Test fun `explicit sync completed during scrolling refreshes immediately after the gesture`() = runTest {
        val controller = HistoryController(this, clock = { 20000_000L })
        var loads = 0
        controller.start("test", "one", window) { range, policy -> flow {
            if (policy.renderPoints > 400) return@flow
            loads++; emit(progress(range, true))
        } }
        runCurrent()
        controller.move(300.0, 600.0); advanceTimeBy(201); runCurrent()
        val before = loads
        controller.interaction(true); controller.refresh(); runCurrent()
        assertEquals(before, loads)
        controller.interaction(false); advanceTimeBy(201); runCurrent()
        assertEquals(before + 1, loads)
        assertEquals(HistoryWindow(300, 600), controller.state.value.visible)
        controller.stop()
    }

    @Test fun `rolling refresh finishing during vertical scroll keeps the timeline coherent until release`() = runTest {
        var now = window.until
        var loads = 0
        val gate = CompletableDeferred<Unit>()
        val controller = HistoryController(this, clock = { now * 1000 })
        controller.start("test", "one", window) { range, policy -> flow {
            if (policy.renderPoints > 400) return@flow
            if (++loads > 1) gate.await()
            emit(progress(range, true))
        } }
        runCurrent(); now += 61
        controller.refresh(silent = true); runCurrent()
        controller.interaction(true); gate.complete(Unit); runCurrent()
        assertEquals(window, controller.state.value.timeline)
        assertEquals(window, controller.state.value.visible)
        assertFalse(controller.state.value.zoomed)
        controller.interaction(false); runCurrent()
        assertEquals(now, controller.state.value.timeline!!.until)
        assertEquals(controller.state.value.timeline, controller.state.value.visible)
        assertFalse(controller.state.value.zoomed)
        controller.stop()
    }

    @Test fun `repeated silent refreshes stay tail only after archive gaps make statistics partial`() = runTest {
        var now = 100_000_000L
        val full = HistoryWindow(now - 730 * 86400L, now)
        val policies = mutableListOf<HistoryRefresh>()
        val controller = HistoryController(this, clock = { now * 1000 })
        controller.start("test", "one", full) { range, policy -> flow {
            policies += policy
            val partial = policies.size > 1
            emit(HistoryProgress(HistoryPlot(range,
                mapOf("t" to if (partial) listOf(HistorySample(range.until, 20.0, 0))
                    else listOf(HistorySample(range.since + 1000, 19.0, 0), HistorySample(range.until, 20.0, 0))),
                coverage = listOf(if (partial) HistoryWindow(policy.networkSince!!, range.until) else range),
                complete = true, statisticsPartial = partial), 1f, 1, 0))
        } }
        runCurrent()
        repeat(3) {
            val previous = now; now += 61
            controller.refresh(silent = true); runCurrent()
            assertEquals(previous + 1 - 2 * HistoryRefresh.SETTLE_SECONDS, policies.last().networkSince)
            assertTrue(controller.state.value.overview!!.statisticsPartial)
            assertTrue(controller.state.value.overview!!.samples.getValue("t").any { it.timestamp <= previous })
        }
        controller.stop()
    }

    @Test fun `unchanged overview gestures keep the request and progress alive`() = runTest {
        val controller = HistoryController(this, clock = { 20000_000L })
        var starts = 0; var cancellations = 0
        controller.start("test", "one", window) { range, drawingPolicy -> flow {
                if (drawingPolicy.renderPoints > 400) return@flow // Drawing cache, not a foreground request.

            starts++
            try { emit(progress(range)); delay(1000); emit(progress(range, true)) }
            catch (e: CancellationException) { cancellations++; throw e }
        } }
        runCurrent()
        repeat(3) {
            controller.interaction(true); controller.move(100.0, 10000.0); controller.interaction(false); runCurrent()
            assertEquals(.25f, controller.state.value.progress)
        }
        advanceTimeBy(1001); runCurrent()
        assertEquals(1, starts); assertEquals(0, cancellations)
        assertTrue(controller.state.value.overview!!.complete)
        controller.stop()
    }

    @Test fun `scrolling during detail loading neither restarts nor redraws the plot`() = runTest {
        val controller = HistoryController(this, clock = { 20000_000L })
        var starts = 0
        controller.start("test", "one", window) { range, drawingPolicy -> flow {
                if (drawingPolicy.renderPoints > 400) return@flow // Drawing cache, not a foreground request.

            starts++
            if (range == window) emit(progress(range, true)) else {
                emit(progress(range)); delay(1000); emit(progress(range, true))
            }
        } }
        runCurrent(); controller.move(300.0, 600.0); advanceTimeBy(201); runCurrent()
        val partial = controller.state.value.detail
        assertNull("Keep the overview while detail is incomplete", partial)
        val retainedOverview = controller.state.value.overview
        controller.interaction(true)
        controller.move(299.9999999, 600.0000001)
        advanceTimeBy(1100); runCurrent()
        assertSame(partial, controller.state.value.detail)
        assertSame(retainedOverview, controller.state.value.overview)
        controller.interaction(false); runCurrent()
        assertTrue(controller.state.value.detail!!.complete)
        assertEquals(2, starts)
        controller.stop()
    }

    @Test fun `real horizontal range change still cancels the superseded producer`() = runTest {
        val controller = HistoryController(this, clock = { 20000_000L })
        var cancellations = 0
        controller.start("test", "one", window) { range, drawingPolicy -> flow {
                if (drawingPolicy.renderPoints > 400) return@flow // Drawing cache, not a foreground request.

            if (range == window) emit(progress(range, true)) else {
                try { delay(1000); emit(progress(range, true)) }
                catch (e: CancellationException) { cancellations++; throw e }
            }
        } }
        runCurrent(); controller.move(300.0, 600.0); advanceTimeBy(201); runCurrent()
        controller.interaction(true); controller.move(500.0, 800.0); controller.interaction(false)
        advanceTimeBy(1500); runCurrent()
        assertEquals(1, cancellations)
        assertEquals(HistoryWindow(500, 800), controller.state.value.detail!!.window)
        controller.stop()
    }

    @Test fun `partial detail retains overview points in its unloaded portion`() {
        val overview = HistoryPlot(window, mapOf("t" to listOf(HistorySample(300, 10.0, 0), HistorySample(500, 11.0, 0))), coverage = listOf(window), complete = true)
        val detail = HistoryPlot(HistoryWindow(200, 600), mapOf("t" to listOf(HistorySample(500, 12.0, 0))), coverage = listOf(HistoryWindow(400, 600)))
        val points = HistoryController.State(overview = overview, detail = detail).groups("t").flatten()
        assertEquals(listOf(300L, 500L), points.map { it.timestamp })
        assertEquals(listOf(10.0, 12.0), points.map { it.value })
    }

    @Test fun `minute detail keeps a continuous line across both overview boundaries`() {
        val overview = HistoryPlot(window, mapOf("t" to listOf(
            HistorySample(300, 10.0, 0), HistorySample(360, 11.0, 0), HistorySample(420, 12.0, 0))),
            coverage = listOf(window), complete = true)
        val detail = HistoryPlot(HistoryWindow(330, 390), mapOf("t" to listOf(HistorySample(360, 11.0, 0))),
            coverage = listOf(HistoryWindow(330, 390)), complete = true)
        val groups = HistoryController.State(overview = overview, detail = detail).groups("t")
        assertEquals("A request boundary is not a measurement gap", 1, groups.size)
        assertEquals(listOf(300L, 360L, 420L), groups.single().map { it.timestamp })
        assertEquals(1, groups.single().map { it.segment }.distinct().size)
    }

    @Test fun `a viewport between readings retains crossing context without inventing statistics`() {
        val overview = HistoryPlot(window, mapOf("t" to listOf(HistorySample(300, 10.0, 0), HistorySample(420, 12.0, 0))),
            coverage = listOf(window), complete = true)
        val minute = HistoryWindow(330, 390)
        val detail = HistoryPlot(minute, coverage = listOf(minute), complete = true)
        val state = HistoryController.State(overview = overview, detail = detail, visible = minute)
        assertEquals(listOf(300L, 420L), state.groups("t").single().map { it.timestamp })
        assertNull(state.statistics("t"))
    }

    @Test fun `downsampled overview continuity survives a seam wider than an hour`() {
        val overview = HistoryPlot(window, mapOf("t" to listOf(HistorySample(100, 10.0, 0), HistorySample(10000, 12.0, 0))),
            coverage = listOf(window), complete = true)
        val detail = HistoryPlot(HistoryWindow(4900, 5100), mapOf("t" to listOf(HistorySample(5000, 11.0, 0))),
            coverage = listOf(HistoryWindow(4900, 5100)), complete = true)
        assertEquals(1, HistoryController.State(overview = overview, detail = detail).groups("t").size)
    }

    @Test fun `stitching preserves real gaps and undownloaded islands`() {
        val overview = HistoryPlot(window, mapOf("t" to listOf(
            HistorySample(100, 10.0, 0), HistorySample(160, 11.0, 0), HistorySample(9000, 12.0, 1))),
            coverage = listOf(window), complete = true)
        val detail = HistoryPlot(HistoryWindow(150, 170), mapOf("t" to listOf(HistorySample(160, 11.0, 0))),
            coverage = listOf(HistoryWindow(150, 170)), complete = true)
        val groups = HistoryController.State(overview = overview, detail = detail).groups("t")
        assertEquals(listOf(100L, 160L, 9000L), groups.single().map { it.timestamp })
        assertEquals(groups.single()[0].segment, groups.single()[1].segment)
        assertNotEquals(groups.single()[1].segment, groups.single()[2].segment)
        val island = overview.copy(coverage = listOf(HistoryWindow(100, 100)))
        val separate = HistoryController.State(overview = island, detail = detail).groups("t")
        assertEquals(listOf(listOf(100L), listOf(160L)), separate.map { group -> group.map { it.timestamp } })
    }

    @Test fun `a context older than the advanced three year overview is clipped to it when zooming back in`() {
        val span = HistoryWindow.MAX_SPAN; val start = 1_000_000_000L
        fun plot(range: HistoryWindow, vararg times: Long) = HistoryPlot(range,
            mapOf("t" to times.map { HistorySample(it, 20.0, 0) }), coverage = listOf(range), complete = true)
        // Prepared at the left edge of the overview that ended a minute earlier.
        val context = plot(HistoryWindow(start, start + 7200), start, start + 30, start + 3600)
        val overview = plot(HistoryWindow(start + 60, start + 60 + span), start + 3600, start + 60 + span)
        val zoom = HistoryWindow(start + 60, start + 3660)
        val state = HistoryController.State(overview = overview, contexts = listOf(context), visible = zoom,
            detail = plot(zoom, start + 3600))
        val points = state.groups("t").flatten().map { it.timestamp }
        assertEquals(listOf(start + 3600, start + 60 + span), points)
    }

    @Test fun `returning to a completed overview cancels pending detail without another download`() = runTest {
        var starts = 0
        var cancellations = 0
        val controller = HistoryController(this, clock = { 20000_000L })
        controller.start("test", "one", window) { range, drawingPolicy -> flow {
                if (drawingPolicy.renderPoints > 400) return@flow // Drawing cache, not a foreground request.

            starts++
            emit(progress(range, complete = range == window))
            if (range != window) try { awaitCancellation() } finally { cancellations++ }
        } }
        runCurrent()
        controller.move(300.0, 600.0); advanceTimeBy(201); runCurrent()
        assertNotNull(controller.state.value.progress)
        repeat(3) {
            controller.interaction(true); controller.move(99.999, 10000.001); controller.interaction(false)
            advanceTimeBy(250); runCurrent()
            assertNull(controller.state.value.progress)
            assertTrue(controller.state.value.overview!!.complete)
            assertNull(controller.state.value.detail)
        }
        assertEquals(2, starts); assertEquals(1, cancellations)
        controller.stop()
    }

    @Test fun `background failure retains data without reopening an error dialog`() = runTest {
        val controller = HistoryController(this, clock = { 20000_000L })
        var fail = false
        controller.start("test", "one", window) { range, drawingPolicy -> flow {
                if (drawingPolicy.renderPoints > 400) return@flow // Drawing cache, not a foreground request.

            if (fail) throw HistoryFailure.Http(500)
            emit(progress(range, true))
        } }
        runCurrent(); val old = controller.state.value.overview; fail = true
        controller.refresh(silent = true, reportFailure = false); runCurrent()
        assertSame(old, controller.state.value.overview)
        assertEquals(0L, controller.state.value.error); assertTrue(controller.state.value.failed)
        controller.refresh(); advanceTimeBy(60001); runCurrent()
        assertEquals(1L, controller.state.value.error)
        controller.stop()
    }
}
