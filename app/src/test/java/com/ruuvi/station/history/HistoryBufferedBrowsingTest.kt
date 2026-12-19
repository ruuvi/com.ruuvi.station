package com.ruuvi.station.history

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HistoryBufferedBrowsingTest {
    @get:Rule val folder = TemporaryFolder()
    private val sensor = "FA:00:00:00:00:01"
    private val scopeKey = HistoryPageCache.hash("buffer-test")
    private val now = 1_900_000_000L

    @Test fun `cache preparation does not download missing neighbors and has a bounded drawing budget`() = runBlocking {
        val cache = HistoryPageCache(folder.newFolder())
        val cached = HistoryWindow(now-7200,now-3600)
        val rows = (cached.until downTo cached.since step 10).map { HistoryReading(it,"14",null) }
        cache.save(HistoryPage(sensor,rows),HistoryQuery(sensor,cached,HistoryMode.DENSE),cached,scopeKey,now*1000)
        val stream = HistoryStream(cache,{ error("Drawing cache must not call the cloud") },{now*1000})
        val range = HistoryWindow(now-10800,now)
        val final = stream.snapshots(HistoryRequest(sensor,range,listOf("t"),scopeKey,"v"),HistoryRefresh.opening(now*1000).copy(cacheOnly=true,renderPoints=1200),
            {_,_->HistoryLocalPage(emptyList(),null)},{mapOf("t" to 20.0)}).last()
        assertEquals(0,final.networkPages)
        assertEquals(listOf(cached),final.plot.coverage)
        assertTrue(final.plot.statisticsPartial)
        assertEquals(rows.size,final.plot.samples.getValue("t").size)
        assertTrue(final.plot.samples.getValue("t").size<=1200)
    }

    @Test fun `three year zoom prefetches only neighbors then pan reuses cached raw history`() = runBlocking {
        val full = HistoryWindow(now-1096*86400L,now)
        val calls = java.util.concurrent.CopyOnWriteArrayList<HistoryQuery>()
        val overviewBlocked = CompletableDeferred<Unit>()
        val stream = HistoryStream(HistoryPageCache(folder.newFolder()),{ q ->
            calls += q
            if (q.window.seconds > 86400) { overviewBlocked.complete(Unit); awaitCancellation() }
            HistoryPage(sensor,(q.window.until downTo q.window.since step 60).take(1500).map { HistoryReading(it,"14",null) })
        },{now*1000})
        val controller = HistoryController(this,clock={now*1000})
        suspend fun settled(check:()->Boolean) = withTimeout(10000) { while(!check()) delay(10) }
        try {
            controller.start(sensor,"three-years",full) { range,policy ->
                stream.snapshots(HistoryRequest(sensor,range,listOf("t"),scopeKey,"v"),policy,{_,_->HistoryLocalPage(emptyList(),null)},{mapOf("t" to 20.0)})
            }
            overviewBlocked.await()
            val beforeZoom = calls.size
            val visible = HistoryWindow(now-10*86400,now-10*86400+3600)
            controller.move(visible.since.toDouble(),visible.until.toDouble())
            settled { controller.state.value.contexts.any { it.coverage.any { it.since < visible.since && it.until > visible.until } } }
            assertEquals(visible,controller.state.value.detail!!.window)
            val before = calls.size
            val pan = HistoryWindow(visible.since+900,visible.until+900)
            controller.interaction(true)
            controller.move(pan.since.toDouble(),pan.until.toDouble())
            // Already prepared points exist on both edges before releasing the finger.
            val points=controller.state.value.groups("t").flatten()
            assertTrue(points.any { it.timestamp <= pan.since })
            assertTrue(points.any { it.timestamp >= pan.until })
            delay(150)
            assertEquals(before,calls.size)
            controller.interaction(false)
            settled { controller.state.value.detail?.window == pan }
            assertTrue(controller.state.value.contexts.size <= 2)
            assertTrue(controller.state.value.contexts.all { it.samples.values.all { rows -> rows.size <=1200 } })
            assertTrue(calls.drop(beforeZoom).all { it.window.seconds <=10803 })
            controller.move(full.since.toDouble(),full.until.toDouble())
        } finally { controller.stop(true) }
    }
}
