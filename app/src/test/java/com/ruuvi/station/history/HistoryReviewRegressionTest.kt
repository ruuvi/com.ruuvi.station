package com.ruuvi.station.history

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.toList
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class HistoryReviewRegressionTest {
    @get:Rule val folder = TemporaryFolder()
    private val scope = HistoryPageCache.hash("synthetic-review")
    private val sensor = "FA:00:00:00:00:01"
    private val window = HistoryWindow(600, 900)
    private val local: HistoryLocalLoad = { _, _ -> HistoryLocalPage(emptyList(), null) }

    @Test fun `adjacent pages preserve freshness when an intermediate response arrives last`() = runBlocking {
        for (empty in listOf(false, true)) {
            val root = folder.newFolder()
            val cache = HistoryPageCache(root)
            for ((bounds, time, value) in listOf(Triple(HistoryWindow(100, 199), 1000L, "01"),
                Triple(HistoryWindow(200, 299), 3000L, if (empty) null else "03"),
                Triple(HistoryWindow(200, 299), 2000L, "02"))) {
                val rows = value?.let { listOf(HistoryReading(bounds.until, it, null)) }.orEmpty()
                cache.save(HistoryPage(sensor, rows), HistoryQuery(sensor, bounds, HistoryMode.DENSE), bounds, scope, time)
            }
            val reopened = HistoryPageCache(root)
            val bounds = HistoryWindow(100, 299)
            val stream = HistoryStream(reopened, { error("Stored coverage must be reused") }, { 2_000_000L })
            val rows = mutableListOf<HistoryReading>()
            stream.read(sensor, bounds, scope, null) { page, _ -> rows += page.readings }
            assertEquals(if (empty) listOf("01") else listOf("01", "03"), rows.sortedBy { it.timestamp }.map { it.data })
            val plot = stream.snapshots(HistoryRequest(sensor, bounds, listOf("t"), scope, "v1"), null, local) {
                mapOf("t" to it.data.toInt(16).toDouble())
            }.toList().last().plot
            assertEquals(if (empty) 1.0 else 3.0, plot.statistics.getValue("t").maximum, 0.0)
        }
    }

    @Test fun `slow decoding cannot settle seconds that were fresh when the server answered`() = runBlocking {
        var clock = 1_000_000L
        val cache = HistoryPageCache(folder.newFolder())
        val stream = HistoryStream(cache, { HistoryPage(sensor, listOf(HistoryReading(800, "00", null),
            HistoryReading(600, "00", null)), observedAtMillis = 1_000_000) }, { clock })
        stream.snapshots(HistoryRequest(sensor, window, listOf("t"), scope, "v1"), null, local) {
            clock += 200_000 // Decode/local merge has become slow, but receipt time has not changed.
            mapOf("t" to 20.0)
        }.toList()
        val saved = cache.candidates(scope, sensor, clock).single()
        assertEquals(700, saved.upper); assertEquals(1_000_000L, saved.created)
        assertEquals(listOf(600L), cache.read(saved, sensor)!!.page.readings.map { it.timestamp })
    }

    @Test fun `a delayed decoded page never supersedes a newer concurrent export response`() = runBlocking {
        var clock = 1_000_000L
        val cache = HistoryPageCache(folder.newFolder())
        val query = HistoryQuery(sensor, window, HistoryMode.DENSE)
        var inserted = false
        val stream = HistoryStream(cache, { HistoryPage(sensor, listOf(HistoryReading(600, "01", null)),
            observedAtMillis = 1_000_000) }, { clock }, settleSeconds = 0)
        stream.snapshots(HistoryRequest(sensor, window, listOf("t"), scope, "v1"), null, local) {
            if (!inserted) {
                inserted = true
                runBlocking { cache.save(HistoryPage(sensor, listOf(HistoryReading(600, "02", null))), query, window, scope, 1_100_000) }
                clock = 1_200_000
            }
            mapOf("t" to 20.0)
        }.toList()
        val rows = mutableListOf<HistoryReading>()
        HistoryStream(cache, { error("Already checked") }, { clock }).read(sensor, window, scope, null) { page, _ -> rows += page.readings }
        assertEquals(listOf("02"), rows.map { it.data })
    }

    @Test fun `quick navigation reuses recently checked pages but still rechecks older recent history`() = runBlocking {
        val now = 1_800_000_000_000L
        val bounds = HistoryWindow(now / 1000 - 1800, now / 1000 - 600)
        val cache = HistoryPageCache(folder.newFolder())
        cache.save(HistoryPage(sensor, emptyList()), HistoryQuery(sensor, bounds, HistoryMode.DENSE), bounds, scope, now)
        var calls = 0
        val stream = HistoryStream(cache, { calls++; HistoryPage(sensor, emptyList()) }, { now })
        val request = HistoryRequest(sensor, bounds, listOf("t"), scope, "v1")
        stream.snapshots(request, HistoryRefresh.browsing(now + 30_000), local) { emptyMap() }.toList()
        assertEquals(0, calls)
        stream.snapshots(request, HistoryRefresh.browsing(now + 61_000), local) { emptyMap() }.toList()
        assertTrue(calls > 0)
    }

    @Test fun `request ordering rejects delayed allowances even after a newer request closes`() {
        HistoryAllowanceUpdates.begin().use { old ->
            HistoryAllowanceUpdates.begin().use { newer ->
                assertTrue(newer.apply(sensor) { it })
                assertFalse(old.apply(sensor) { it })
            }
            assertFalse(old.apply(sensor) { it })
            assertTrue(old.apply("different-sensor") { it })
        }
        HistoryAllowanceUpdates.begin().use { assertTrue(it.apply(sensor) { fresh -> fresh }) }
    }

    @Test fun `clear and prune report a preview they cannot delete instead of claiming success`() {
        for (prune in listOf(false, true)) {
            val root = folder.newFolder()
            val store = HistoryPreviewStore(root)
            val blocked = File(root, HistoryPageCache.hash(sensor) + ".blocked.json").apply { mkdir() }
            File(blocked, "child").writeText("synthetic")
            try {
                if (prune) store.prune(sensor, 100) else store.remove(scope, sensor)
                fail("Deletion failed and must be reported")
            } catch (_: java.io.IOException) { }
            blocked.deleteRecursively()
            if (prune) assertTrue(store.prune(sensor, 100)) else store.remove(scope, sensor)
        }
    }
}
