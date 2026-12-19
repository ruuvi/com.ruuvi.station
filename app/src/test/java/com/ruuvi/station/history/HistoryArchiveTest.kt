package com.ruuvi.station.history

import com.google.gson.Gson
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HistoryArchiveTest {
    @get:Rule val folder = TemporaryFolder()
    private val sensor = "FA:00:00:00:00:01"
    private val other = "FA:00:00:00:00:02"
    private val scope = HistoryPageCache.hash("synthetic-session")
    private val local: HistoryLocalLoad = { _, _ -> HistoryLocalPage(emptyList(), null) }
    private val decode: HistoryDecode = { mapOf("t" to 20.0) }
    private fun page(sensor: String, times: List<Long>) = HistoryPage(sensor, times.map { HistoryReading(it, "00", null) })

    @Test fun `delayed older responses never replace newer readings or empty coverage`() = runBlocking {
        for (empty in listOf(false, true)) {
            val archive = HistoryPageCache(folder.newFolder())
            val bounds = HistoryWindow(100, 300)
            val query = HistoryQuery(sensor, bounds, HistoryMode.DENSE)
            archive.save(HistoryPage(sensor, if (empty) emptyList() else listOf(HistoryReading(200, "02", null))), query, bounds, scope, 2000)
            archive.save(HistoryPage(sensor, listOf(HistoryReading(200, "01", null))), query, bounds, scope, 1000)
            val rows = mutableListOf<HistoryReading>()
            val complete = HistoryStream(archive, { error("Already covered") }, { 3_000_000L }).read(sensor, bounds, scope, null) { page, _ -> rows += page.readings }
            assertTrue(complete)
            assertEquals(if (empty) emptyList() else listOf("02"), rows.map { it.data })
        }
    }

    @Test fun `equal timestamp write order survives pruning and restart`() = runBlocking {
        val root = folder.newFolder(); val archive = HistoryPageCache(root)
        for ((bounds, value) in listOf(HistoryWindow(100, 1700) to "01", HistoryWindow(1000, 2600) to "02")) {
            val rows = (0 until 1500).reversed().map { HistoryReading(bounds.since + it, value, null) }
            archive.save(HistoryPage(sensor, rows), HistoryQuery(sensor, bounds, HistoryMode.DENSE), bounds, scope, 3000)
        }
        archive.prune(sensor, 500)
        val rows = mutableListOf<HistoryReading>()
        val complete = HistoryStream(HistoryPageCache(root), { error("Already covered") }, { 4_000_000L })
            .read(sensor, HistoryWindow(1000, 1100), scope, null) { page, _ -> rows += page.readings }
        assertTrue(complete); assertEquals(101, rows.size); assertTrue(rows.all { it.data == "02" })
    }

    @Test fun `failed index publication removes only the unpublished page`() = runBlocking {
        val root = folder.newFolder(); val archive = HistoryPageCache(root)
        val bounds = HistoryWindow(100, 200); val query = HistoryQuery(sensor, bounds, HistoryMode.DENSE)
        archive.save(page(sensor, listOf(200)), query, bounds, scope, 1000)
        val index = root.walkTopDown().single { it.name == "index.json" }
        val original = index.readBytes(); check(index.delete()); check(index.mkdir()); File(index, "block").writeText("blocked")
        try { archive.save(page(sensor, listOf(200)), query, bounds, scope, 2000); fail("Expected publication failure") }
        catch (_: Exception) { }
        check(index.deleteRecursively()); index.writeBytes(original)
        assertEquals(2, index.parentFile!!.listFiles()!!.count { it.extension == "json" })
        val reopened = HistoryPageCache(root); val entry = reopened.candidates(scope, sensor, 3000).single()
        assertNotNull(reopened.read(entry, sensor))
    }

    @Test fun `failure after publishing a pruned index never removes its replacement pages`() = runBlocking {
        val root = folder.newFolder()
        val archive = HistoryPageCache(root)
        val bounds = HistoryWindow(100, 200)
        archive.save(page(sensor, listOf(200, 100)), HistoryQuery(sensor, bounds, HistoryMode.DENSE), bounds, scope, 1000)
        var publications = 0
        try {
            archive.prune(sensor, 150) { publish ->
                publish()
                if (++publications == 2) throw java.io.IOException("Synthetic transaction completion failure")
                true
            }
            fail("Expected transaction completion to fail")
        } catch (_: java.io.IOException) { }
        val reopened = HistoryPageCache(root)
        val entry = reopened.candidates(scope, sensor, 1000).single()
        assertEquals(HistoryWindow(150, 200), entry.window)
        assertEquals(listOf(200L), reopened.read(entry, sensor)!!.page.readings.map { it.timestamp })
        assertEquals(2, root.walkTopDown().count { it.isFile && it.extension == "json" })
    }

    @Test fun `pruning denied after preparation preserves archive and both disk and memory previews`() = runBlocking {
        val root = folder.newFolder()
        val archive = HistoryPageCache(root)
        val bounds = HistoryWindow(100, 200)
        archive.save(page(sensor, listOf(200, 100)), HistoryQuery(sensor, bounds, HistoryMode.DENSE), bounds, scope, 1000)
        val plot = HistoryPlot(bounds, mapOf("t" to listOf(HistorySample(100, 1.0, 0), HistorySample(200, 2.0, 0))),
            coverage = listOf(bounds), complete = true)
        archive.previews.save(scope, sensor, "v", plot)
        fun files() = root.walkTopDown().filter { it.isFile }.associate { it.relativeTo(root).path to it.readText() }
        val before = files()
        assertFalse(archive.prune(sensor, 150) { false })
        assertEquals(before, files())
        assertEquals(2, archive.previews.peek(scope, sensor, "v", bounds)!!.samples.getValue("t").size)
        // Preview preparation may succeed, then a plan upgrade can refuse the raw index commit.
        var checks = 0
        assertFalse(archive.prune(sensor, 150) { publish -> if (++checks == 1) { publish(); true } else false })
        val entry = archive.candidates(scope, sensor, 1000).single()
        assertEquals(bounds, entry.window)
        assertEquals(listOf(200L, 100L), archive.read(entry, sensor)!!.page.readings.map { it.timestamp })
        assertTrue(root.walkTopDown().none { it.extension == "tmp" })
        assertEquals(1, root.walkTopDown().count { it.name.matches(Regex("[0-9a-f-]{36}\\.json")) })
        assertTrue(archive.prune(sensor, 150))
        val retained = archive.candidates(scope, sensor, 1000).single()
        assertEquals(HistoryWindow(150, 200), retained.window)
        assertEquals(listOf(200L), archive.read(retained, sensor)!!.page.readings.map { it.timestamp })
    }

    @Test fun `newer sparse response wins over dense archive for graph and export even when empty`() = runBlocking {
        for (replacement in listOf(emptyList(), listOf(150L))) {
            val archive = HistoryPageCache(folder.newFolder())
            val bounds = HistoryWindow(100, 200)
            archive.save(page(sensor, listOf(200, 100)), HistoryQuery(sensor, bounds, HistoryMode.DENSE), bounds, scope, 1000)
            archive.save(page(sensor, replacement), HistoryQuery(sensor, bounds, HistoryMode.SPARSE), bounds, scope, 2000)
            val stream = HistoryStream(archive, { error("Covered history must not be downloaded") }, { 3_000_000L })
            val plot = stream.snapshots(HistoryRequest(sensor, bounds, listOf("t"), scope, "v"), null, local, decode).last().plot
            assertEquals(replacement.sorted(), plot.samples["t"].orEmpty().map { it.timestamp })
            val exported = mutableListOf<Long>()
            stream.read(sensor, bounds, scope, null) { page, _ -> exported += page.readings.map { it.timestamp } }
            assertEquals(replacement, exported)
        }
    }

    @Test fun `three year A B A navigation and app restart reuse archive then request only the unsettled tail`() = runBlocking {
        val root = folder.newFolder()
        var now = 1_800_000_000L
        val duration = 1096 * 86400L
        val origin = now - duration
        val requests = mutableListOf<HistoryQuery>()
        var archive = HistoryPageCache(root)
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        var controller = HistoryController(owner) { now * 1000 }
        fun stream() = HistoryStream(archive, { query ->
            synchronized(requests) { requests += query }; delay(2)
            val last = origin + (query.window.until - origin) / 900 * 900
            page(query.sensor, generateSequence(last) { it - 900 }.takeWhile { it >= query.window.since }.take(1500).toList())
        }, { now * 1000 })
        suspend fun open(id: String) {
            val source = stream()
            val window = HistoryWindow(now - duration, now)
            controller.start(id, id, window) { bounds, refresh -> source.snapshots(HistoryRequest(id, bounds, listOf("t"), scope, "v1"), refresh, local, decode) }
            withTimeout(30000) { controller.state.first { it.sensor == id && it.overview?.complete == true } }
            assertEquals(duration / 900 + 1, controller.state.value.overview!!.readings)
        }
        try {
            open(sensor); controller.stop(); open(other); controller.stop()
            synchronized(requests) { requests.clear() }
            val began = System.nanoTime()
            open(sensor)
            // Only the newest seconds, where a late reading may still arrive, are asked for again.
            fun unsettledOnly(since: Long = now) = synchronized(requests) {
                requests.isNotEmpty() && requests.all { it.window.since > since - HistoryRefresh.SETTLE_SECONDS }
            }
            assertTrue(unsettledOnly()); assertNull(controller.state.value.progress)
            println("Synthetic three-year A/B/A archive reopen: ${(System.nanoTime() - began) / 1_000_000}ms; readings=${duration / 900 + 1}; HTTP=${requests.size}")
            controller.stop(); requests.clear()
            archive = HistoryPageCache(root); controller = HistoryController(owner) { now * 1000 }
            open(sensor); assertTrue(unsettledOnly()); controller.stop(); requests.clear()
            val synced = now; now += 2 * 86400 // dense readings have now aged into the sparse lane
            open(sensor)
            assertTrue(requests.isNotEmpty()); assertTrue(requests.all { it.window.since > synced - HistoryRefresh.SETTLE_SECONDS })
            controller.stop(); requests.clear(); open(sensor); assertTrue(unsettledOnly())
            requests.clear()
            var exported = 0L
            stream().read(sensor, HistoryWindow(now - duration, now), scope, HistoryRefresh.opening(now * 1000)) { page, _ -> exported += page.readings.size }
            assertEquals(duration / 900 + 1, exported); assertTrue(unsettledOnly())
        } finally { controller.stop(); owner.cancel() }
    }

    @Test fun `cache-only preparation never says downloading and a missing file repairs only its range`() = runBlocking {
        val root = folder.newFolder(); val now = 2_000_000L
        val window = HistoryWindow(100, 6100)
        val requests = mutableListOf<HistoryQuery>()
        fun stream(cache: HistoryPageCache) = HistoryStream(cache, { q ->
            requests += q
            page(q.sensor, (q.window.until downTo q.window.since).take(1500))
        }, { now * 1000 })
        val archive = HistoryPageCache(root)
        stream(archive).snapshots(HistoryRequest(sensor, window, listOf("t"), scope, "v"), HistoryRefresh.opening(now * 1000), local, decode).last()
        requests.clear()
        val warm = stream(HistoryPageCache(root)).snapshots(HistoryRequest(sensor, window, listOf("t"), scope, "v"), HistoryRefresh.opening(now * 1000 + 1), local, decode).toList()
        assertTrue(requests.isEmpty()); assertTrue(warm.none { it.downloading }); assertEquals(6001L, warm.last().plot.readings)
        val entry = archive.candidates(scope, sensor, now * 1000).first { it.lower > window.since && it.upper < window.until }
        root.walkTopDown().single { it.name == "${entry.id}.json" }.delete()
        val repaired = stream(HistoryPageCache(root)).snapshots(HistoryRequest(sensor, window, listOf("t"), scope, "v"), HistoryRefresh.opening(now * 1000), local, decode).last()
        assertEquals(6001L, repaired.plot.readings)
        assertTrue(requests.isNotEmpty()); assertTrue(requests.all { it.window.intersect(entry.window) == it.window })
    }

    @Test fun `minute pages compact and newer overlap replaces rows without erasing adjacent history`() = runBlocking {
        val root = folder.newFolder(); val archive = HistoryPageCache(root)
        repeat(100) { index ->
            val window = HistoryWindow(index * 60L, index * 60L + 59)
            archive.save(page(sensor, listOf(window.until)), HistoryQuery(sensor, window, HistoryMode.DENSE), window, scope, 1000)
        }
        val entries = HistoryPageCache(root).candidates(scope, sensor, 1000)
        assertEquals(1, entries.size); assertEquals(HistoryWindow(0, 5999), entries.single().window)
        assertEquals(100, archive.read(entries.single(), sensor)!!.page.readings.size)
        val replacement = HistoryWindow(60, 119)
        archive.save(page(sensor, emptyList()), HistoryQuery(sensor, replacement, HistoryMode.DENSE), replacement, scope, 1000)
        val merged = archive.candidates(scope, sensor, 1000).single()
        assertEquals(99, archive.read(merged, sensor)!!.page.readings.size)
        assertFalse(archive.read(merged, sensor)!!.page.readings.any { it.timestamp in replacement })
    }

    @Test fun `legacy cache migration preserves raw values coverage and old files`() = runBlocking {
        val legacy = folder.newFolder(); val destination = folder.newFolder()
        val cached = HistoryPageCache.Cached(page(sensor, listOf(200, 100)), "v", listOf(mapOf("t" to 20.0), mapOf("t" to 10.0)))
        val bytes = Gson().toJson(cached).toByteArray()
        val entry = HistoryPageCache.Entry(UUID.randomUUID().toString(), scope, HistoryPageCache.hash(sensor), HistoryMode.SPARSE, 100, 200, 1000, bytes.size.toLong())
        File(legacy, "${entry.id}.json").writeBytes(bytes)
        File(legacy, "index.json").writeText(Gson().toJson(listOf(entry)))
        repeat(2) {
            val archive = HistoryPageCache(destination, legacyRoot = legacy)
            val imported = archive.candidates(scope, sensor, 1000).single()
            assertEquals(entry, imported); assertEquals(cached, archive.read(imported, sensor))
        }
        assertTrue(File(legacy, "${entry.id}.json").exists())
    }

    @Test fun `export does not redownload adjacent archive pages compacted by its own new tail`() = runBlocking {
        val archive = HistoryPageCache(folder.newFolder()); val stored = HistoryWindow(10, 50)
        archive.save(page(sensor, (50L downTo 10).toList()), HistoryQuery(sensor, stored, HistoryMode.SPARSE), stored, scope, 0)
        val requests = mutableListOf<HistoryQuery>(); val exported = mutableListOf<Long>()
        val stream = HistoryStream(archive, { q -> requests += q; page(sensor, (q.window.until downTo q.window.since).toList()) }, { 2_000_000_000L })
        stream.read(sensor, HistoryWindow(0, 100), scope, HistoryRefresh.opening(2_000_000_000L)) { page, _ -> exported += page.readings.map { it.timestamp } }
        assertEquals((100L downTo 0).toList(), exported)
        assertEquals(listOf(HistoryWindow(51, 100), HistoryWindow(0, 9)), requests.map { it.window })
    }

    @Test fun `reopening finds a reading uploaded late into the archived last hour and keeps that hour drawn while asking`() = runBlocking {
        var now = 2_000_000L
        val cloud = mutableListOf(now - 7000, now - 1200)
        val requests = mutableListOf<HistoryQuery>()
        var gate: CompletableDeferred<Unit>? = null
        val stream = HistoryStream(HistoryPageCache(folder.newFolder()), { q ->
            synchronized(requests) { requests += q }; gate?.await()
            page(q.sensor, cloud.filter { it in q.window }.sortedDescending())
        }, { now * 1000 })
        fun load(refresh: HistoryRefresh?) = stream.snapshots(HistoryRequest(sensor, HistoryWindow(now - 10000, now), listOf("t"), scope, "v"), refresh, local, decode)
        assertEquals(2L, load(null).last().plot.readings)
        // A gateway back online uploads a reading into seconds the archive already holds as checked.
        val synced = now; cloud += now - 1800; now += 1200
        val tail = HistoryRefresh(synced + 1, now * 1000, networkSince = synced + 1 - 2 * HistoryRefresh.SETTLE_SECONDS)
        assertEquals(2L, load(tail).last().plot.readings)
        synchronized(requests) { requests.clear() }
        gate = CompletableDeferred()
        val updates = mutableListOf<HistoryProgress>()
        withTimeout(10000) { load(HistoryRefresh.reopening(now * 1000)).collect { updates += it; if (it.downloading) gate!!.complete(Unit) } }
        // The hour being asked for again is still drawn from the archive, without the late reading.
        val asking = updates.first { it.downloading }.plot
        assertEquals(listOf(synced - 7000, synced - 1200), asking.samples.getValue("t").map { it.timestamp })
        assertFalse(asking.complete)
        val reopened = updates.last().plot
        assertEquals(3L, reopened.readings); assertTrue(reopened.complete); assertFalse(reopened.statisticsPartial)
        assertEquals(listOf(synced - 7000, synced - 1800, synced - 1200), reopened.samples.getValue("t").map { it.timestamp })
        // Recheck stale parts of the hour, preserving the newer response's freshness.
        assertEquals(now, requests.first().window.until)
        assertTrue(requests.any { synced - 1800 in it.window })
        assertTrue(requests.all { it.window.since >= now - HistoryRefresh.RECHECK_SECONDS })
        val freshlyChecked = HistoryWindow(synced + 601, now - HistoryRefresh.SETTLE_SECONDS)
        assertTrue(requests.none { it.window.intersect(freshlyChecked) != null })
        // The answer is archived: the next tail refresh draws it without asking for that hour.
        gate = null; synchronized(requests) { requests.clear() }; val before = now; now += 60
        val next = load(HistoryRefresh(before + 1, now * 1000, networkSince = before + 1 - 2 * HistoryRefresh.SETTLE_SECONDS)).last().plot
        assertEquals(3L, next.readings); assertTrue(requests.all { it.window.since > before - 2 * HistoryRefresh.SETTLE_SECONDS })
        // An export with the same policy rechecks the same hour of an archive saved before it began.
        val late = now - 2000; cloud += late; now += 60; requests.clear()
        val exported = mutableListOf<Long>()
        stream.read(sensor, HistoryWindow(now - 10000, now), scope, HistoryRefresh.reopening(now * 1000)) { page, _ -> exported += page.readings.map { it.timestamp } }
        assertEquals(listOf(late, synced - 1200, synced - 1800, synced - 7000), exported)
        assertTrue(requests.isNotEmpty()); assertTrue(requests.all { it.window.since >= now - HistoryRefresh.RECHECK_SECONDS })
    }

    @Test fun `a partly archived window opened offline also draws the local readings the archive lacks`() = runBlocking {
        val root = folder.newFolder(); val archive = HistoryPageCache(root)
        val now = 2_000_000L; val window = HistoryWindow(now - 20000, now - 10000)
        val covered = HistoryWindow(window.since, window.since + 4000)
        archive.save(page(sensor, listOf(covered.since + 100)), HistoryQuery(sensor, covered, HistoryMode.DENSE), covered, scope, now * 1000)
        val stored = listOf(window.since + 50, window.until - 500)
        val phone: HistoryLocalLoad = { range, _ ->
            HistoryLocalPage(stored.filter { it in range }.sortedDescending().map { HistoryValues(it, mapOf("t" to 5.0)) }, null)
        }
        var online = false
        val requests = mutableListOf<HistoryQuery>()
        // The request fails only once the graph has received what was drawn before it.
        var drawn = CompletableDeferred<Unit>()
        val stream = HistoryStream(archive, { q ->
            if (!online) { drawn.await(); throw javax.net.ssl.SSLException("offline") }
            requests += q; page(q.sensor, emptyList())
        }, { now * 1000 })
        fun load(id: String, range: HistoryWindow) = stream.snapshots(HistoryRequest(id, range, listOf("t"), scope, "v"), HistoryRefresh.opening(now * 1000),
            phone, decode, null) { HistoryLocalPreview.load(range, listOf("t"), phone) }
        suspend fun offline(id: String, range: HistoryWindow): HistoryPlot {
            val shown = mutableListOf<HistoryProgress>(); drawn = CompletableDeferred()
            try { withTimeout(10000) { load(id, range).collect { shown += it; if (it.downloading) drawn.complete(Unit) } }; fail("Expected the offline failure") }
            catch (_: javax.net.ssl.SSLException) { }
            return shown.last().plot
        }
        val partly = offline(sensor, window)
        assertEquals(listOf(window.since + 50, covered.since + 100, window.until - 500), partly.samples.getValue("t").map { it.timestamp })
        assertFalse(partly.complete)
        // An archived range whose file is gone covers nothing either.
        val whole = HistoryWindow(window.since, window.until)
        archive.save(page(other, listOf(whole.since + 100)), HistoryQuery(other, whole, HistoryMode.DENSE), whole, scope, now * 1000)
        val entry = archive.candidates(scope, other, now * 1000).single()
        root.walkTopDown().single { it.name == "${entry.id}.json" }.delete()
        assertEquals(stored, offline(other, whole).samples.getValue("t").map { it.timestamp })
        // Local readings never count as downloaded: everything outside the archive is still requested.
        online = true
        val complete = load(sensor, window).last().plot
        assertTrue(complete.complete); assertFalse(complete.statisticsPartial)
        assertEquals(listOf(HistoryWindow(covered.until + 1, window.until)), requests.map { it.window })
    }

    @Test fun `damaged index never deletes stored page files`() = runBlocking {
        val root = folder.newFolder(); val archive = HistoryPageCache(root); val window = HistoryWindow(0, 100)
        archive.save(page(sensor, listOf(100, 0)), HistoryQuery(sensor, window, HistoryMode.SPARSE), window, scope, 0)
        val entry = archive.candidates(scope, sensor, 100).single()
        val path = root.walkTopDown().single { it.name == "${entry.id}.json" }
        File(path.parentFile, "index.json").writeText("broken")
        try { HistoryPageCache(root).candidates(scope, sensor, 100); fail("A damaged index must report failure") } catch (_: Exception) { }
        assertTrue(path.isFile)
    }
    @Test fun `many sensors keep independent archives even after metadata leaves memory`() = runBlocking {
        val root = folder.newFolder(); val archive = HistoryPageCache(root, 230)
        val sensors = (1..12).map { "FA:00:00:00:00:%02X".format(it) }
        for (id in sensors) {
            val window = HistoryWindow(1, 1)
            archive.save(page(id, listOf(1)), HistoryQuery(id, window, HistoryMode.DENSE), window, scope, 0)
        }
        for (id in sensors) {
            val entries = archive.candidates(scope, id, 100)
            assertEquals(1, entries.size)
            assertEquals(listOf(1L), archive.read(entries.single(), id)!!.page.readings.map { it.timestamp })
        }
    }

    @Test fun `compaction cannot let another older overlap hide a newly replaced reading`() = runBlocking {
        val archive = HistoryPageCache(folder.newFolder())
        suspend fun save(window: HistoryWindow, times: List<Long>, time: Long, payload: String) {
            archive.save(HistoryPage(sensor, times.sortedDescending().map { HistoryReading(it, payload, null) }),
                HistoryQuery(sensor, window, HistoryMode.SPARSE), window, scope, time)
        }
        save(HistoryWindow(0, 2999), (0L..2998 step 2).toList(), 1, "00")
        save(HistoryWindow(1000, 3999), (1001L..3999 step 2).toList(), 2, "00")
        save(HistoryWindow(1400, 1499), (1400L..1498 step 2).toList(), 3, "64")
        val stream = HistoryStream(archive, { error("Stored coverage must be reused") }, { 2_000_000_000L })
        val result = stream.snapshots(HistoryRequest(sensor, HistoryWindow(0, 3999), listOf("t"), scope, "raw"), HistoryRefresh.opening(2_000_000_000L), local) {
            mapOf("t" to it.data.toInt(16).toDouble())
        }.last().plot
        assertEquals(2000L, result.readings)
        assertEquals(100.0, result.statistics.getValue("t").maximum, 0.0)
    }

}
