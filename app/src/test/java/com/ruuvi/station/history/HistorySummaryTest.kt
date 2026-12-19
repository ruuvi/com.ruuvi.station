package com.ruuvi.station.history

import kotlinx.coroutines.flow.last
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import timber.log.Timber

class HistorySummaryTest {
    @get:Rule val folder = TemporaryFolder()
    private val sensor = "FA:00:00:00:00:01"
    private val scope = HistoryPageCache.hash("summary-fixture")
    private val decode: HistoryDecode = { mapOf("t" to (it.timestamp % 101).toDouble(), "p" to (1000 + it.timestamp % 17).toDouble()) }

    @Test fun `rolling three year archive reuses interior summaries and matches a fresh raw replay`() = runBlocking {
        val root = folder.newFolder()
        var now = 1_800_000_000L
        val start = now - HistoryWindow.MAX_SPAN
        var localRow: HistoryValues? = null
        val local: HistoryLocalLoad = { range, _ -> HistoryLocalPage(listOfNotNull(localRow?.takeIf { it.timestamp in range }), null) }
        val queries = mutableListOf<HistoryQuery>()
        val source: suspend (HistoryQuery) -> HistoryPage = { query ->
            queries += query
            val newest = start + (query.window.until - start) / 900 * 900
            val rows = (newest downTo maxOf(start, query.window.since) step 900).take(1500)
                .map { HistoryReading(it, "00", null) }
            HistoryPage(sensor, rows)
        }
        val cache = HistoryPageCache(root)
        fun stream(archive: HistoryPageCache) = HistoryStream(archive, source, { now * 1000 }, settleSeconds = 0)
        fun request(key: String = "v1") = HistoryRequest(sensor, HistoryWindow(now - HistoryWindow.MAX_SPAN, now), listOf("t", "p"), scope, key)
        var reads = 0
        val logger = object : Timber.DebugTree() {
            override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
                if (message.startsWith("History timing stage=archive_read ")) reads++
            }
        }
        Timber.plant(logger)
        try {
            val cold = stream(cache).snapshots(request(), null, local, decode).last().plot
            assertEquals(HistoryWindow.MAX_SPAN / 900 + 1, cold.readings)
            reads = 0
            val baselineStart = System.nanoTime()
            val baseline = stream(cache).snapshots(request(), null, local, decode).last().plot
            val baselineMillis = (System.nanoTime() - baselineStart) / 1_000_000
            val baselineReads = reads
            assertTrue(baselineReads > 60)
            assertEquals(cold.statistics, baseline.statistics)
            repeat(3) {
                now += 60; reads = 0; queries.clear()
                val warmStart = System.nanoTime()
                val warm = stream(cache).snapshots(request(), HistoryRefresh.live(now * 1000), local, decode).last().plot
                val warmMillis = (System.nanoTime() - warmStart) / 1_000_000
                val warmReads = reads
                assertTrue("Only changed boundary pages need raw replay: $warmReads/$baselineReads", warmReads <= 3)
                assertTrue(queries.all { it.window.seconds <= 61 })
                val rebuilt = stream(HistoryPageCache(root)).snapshots(request(), null, local, decode).last().plot
                assertEquals(rebuilt, warm)
                println("Synthetic three-year refresh: initial raw replay=${baselineMillis}ms/$baselineReads pages; summary refresh=${warmMillis}ms/$warmReads pages")
            }
            // Newly collected local history invalidates reuse for its range only.
            localRow = HistoryValues(start + 500_000, mapOf("t" to 10000.0, "p" to 1200.0))
            val localPlot = stream(cache).snapshots(request(), null, local, decode).last().plot
            val rebuilt = stream(HistoryPageCache(root)).snapshots(request(), null, local, decode).last().plot
            assertEquals(rebuilt, localPlot)
            assertEquals(10000.0, localPlot.statistics.getValue("t").maximum, 0.0)
            // Calibration is part of the key, not a mutation of previously reduced values.
            val calibrated: HistoryDecode = { decode(it).mapValues { (_, value) -> value + 7 } }
            val changed = stream(cache).snapshots(request("v2"), null, local, calibrated).last().plot
            assertEquals(stream(HistoryPageCache(root)).snapshots(request("v2"), null, local, calibrated).last().plot, changed)
            // Missing files never inherit the summary's old coverage.
            val entry = cache.candidates(scope, sensor, now * 1000).first { it.window.seconds > 100_000 }
            root.walkTopDown().single { it.name == "${entry.id}.json" }.delete()
            queries.clear()
            val repaired = stream(cache).snapshots(request("v2"), null, local, calibrated).last().plot
            assertTrue(queries.any { it.window.intersect(entry.window) != null })
            assertEquals(changed.statistics, repaired.statistics)
        } finally { Timber.uproot(logger) }
    }

    @Test fun `later sampler updates cannot mutate an already saved page summary`() {
        val window = HistoryWindow(0, 100)
        val source = HistorySampler(window, listOf("t"))
        source.addPage(listOf(HistoryValues(0, mapOf("t" to 1.0))))
        val before = source.plot(listOf(window), true)
        val saved = source.snapshot()
        source.addPage(listOf(HistoryValues(100, mapOf("t" to 1000.0))))
        val target = HistorySampler(window, listOf("t"))
        saved.addTo(target)
        assertEquals(before, target.plot(listOf(window), true))
    }

    @Test fun `page summaries preserve exact weighted statistics extrema and gap segments`() {
        val window = HistoryWindow(0, 100_000)
        val pages = listOf((0L..9000L step 10), (14000L..20000L step 17), (30000L..100_000L step 23))
            .map { times -> times.map { HistoryValues(it, mapOf("t" to (it % 997).toDouble())) } }
        val raw = HistorySampler(window, listOf("t"))
        val summarized = HistorySampler(window, listOf("t"))
        for (page in pages) {
            raw.addPage(page)
            val part = HistorySampler(window, listOf("t"))
            part.addPage(page); part.snapshot().addTo(summarized)
        }
        assertEquals(raw.plot(listOf(window), true), summarized.plot(listOf(window), true))
    }
}
