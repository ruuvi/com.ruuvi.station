package com.ruuvi.station.history

import com.google.gson.Gson
import com.google.gson.JsonParser
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class HistoryPersistenceTest {
    @get:Rule val folder = TemporaryFolder()
    private val sensor = "FA:00:00:00:00:01"
    private val scope = HistoryPageCache.hash("synthetic-session")
    private val window = HistoryWindow(100, 200)
    private val page = HistoryPage(sensor, listOf(HistoryReading(200, "00", -50)))

    @Test fun `new archives write stable names at every persisted level`() = runBlocking {
        val root = folder.newFolder(); val cache = HistoryPageCache(root)
        cache.save(page, HistoryQuery(sensor, window, HistoryMode.DENSE), window, scope, 1000)
        val index = JsonParser.parseString(root.walkTopDown().single { it.name == "index.json" }.readText()).asJsonArray[0].asJsonObject
        assertEquals(setOf("id", "scope", "sensor", "mode", "lower", "upper", "created", "bytes", "coverageVersion"), index.keySet())
        assertEquals("DENSE", index["mode"].asString)
        val raw = JsonParser.parseString(root.walkTopDown().single { it.name == "${index["id"].asString}.json" }.readText()).asJsonObject
        assertEquals(setOf("page"), raw.keySet())
        assertEquals(setOf("sensor", "readings"), raw["page"].asJsonObject.keySet())
        assertEquals(setOf("timestamp", "data", "rssi"), raw["page"].asJsonObject["readings"].asJsonArray[0].asJsonObject.keySet())
        val reopened = HistoryPageCache(root)
        assertEquals(page, reopened.read(reopened.candidates(scope, sensor, 1000).single(), sensor)!!.page)
    }

    @Test fun `pre-fix minified release archive retains raw history and coverage`() = runBlocking {
        for (mode in listOf("DENSE", "q", "SPARSE", "r")) {
            val root = folder.newFolder(); val id = UUID.randomUUID().toString()
            val key = HistoryPageCache.hash(sensor)
            val dir = File(File(root, HistoryPageCache.hash(scope)), key).apply { mkdirs() }
            val raw = """{"a":{"a":"$sensor","b":[{"a":200,"b":"00","c":-50}]},"b":"v1","c":[{"t":20.0}]}"""
            File(dir, "$id.json").writeText(raw)
            File(dir, "index.json").writeText("""[{"a":"$id","b":"$scope","c":"$key","d":"$mode","e":100,"f":200,"g":1000,"h":${raw.toByteArray().size}}]""")
            val cache = HistoryPageCache(root)
            val entry = cache.candidates(scope, sensor, 1000).single()
            assertEquals(window, entry.window)
            assertEquals(if (mode in listOf("DENSE", "q")) HistoryMode.DENSE else HistoryMode.SPARSE, entry.mode)
            val loaded = cache.read(entry, sensor)!!
            assertEquals(page, loaded.page)
            assertEquals(listOf(mapOf("t" to 20.0)), loaded.values)
            assertTrue(File(dir, "$id.json").isFile)
        }
    }

    @Test fun `clear works with damaged index and leaves other sensors and sessions intact`() = runBlocking {
        val root = folder.newFolder(); val cache = HistoryPageCache(root)
        val otherSensor = "FA:00:00:00:00:02"; val otherScope = HistoryPageCache.hash("another-session")
        for ((s, id) in listOf(scope to sensor, scope to otherSensor, otherScope to sensor)) {
            cache.save(page.copy(sensor = id), HistoryQuery(id, window, HistoryMode.DENSE), window, s, 1000)
        }
        val target = cache.candidates(scope, sensor, 1000).single()
        val raw = root.walkTopDown().single { it.name == "${target.id}.json" }
        File(raw.parentFile, "index.json").writeText("broken")
        val reopened = HistoryPageCache(root)
        reopened.remove(scope, sensor)
        assertFalse(raw.exists())
        assertTrue(reopened.candidates(scope, sensor, 1000).isEmpty())
        assertEquals(page.copy(sensor = otherSensor), reopened.read(reopened.candidates(scope, otherSensor, 1000).single(), otherSensor)!!.page)
        assertEquals(page, reopened.read(reopened.candidates(otherScope, sensor, 1000).single(), sensor)!!.page)
    }

    @Test fun `clear before legacy import never resurrects cleared pages`() = runBlocking {
        val legacy = folder.newFolder(); val root = folder.newFolder()
        val raw = Gson().toJson(HistoryPageCache.Cached(page)); val id = UUID.randomUUID().toString()
        File(legacy, "$id.json").writeText(raw)
        File(legacy, "index.json").writeText(Gson().toJson(listOf(HistoryPageCache.Entry(id, scope,
            HistoryPageCache.hash(sensor), HistoryMode.DENSE, 100, 200, 1000, raw.toByteArray().size.toLong()))))
        HistoryPageCache(root, legacyRoot = legacy).remove(scope, sensor)
        assertTrue(HistoryPageCache(root, legacyRoot = legacy).candidates(scope, sensor, 1000).isEmpty())
        assertTrue(File(legacy, "$id.json").exists())
    }

    @Test fun `damaged legacy index is skipped without blocking the archive or touching old files`() = runBlocking {
        val id = UUID.randomUUID().toString()
        for (index in listOf("broken", "", "{}", """[{"id":"not-a-uuid"}]""",
            """[{"id":"$id","scope":"$scope","sensor":"short","mode":"DENSE","lower":100,"upper":200,"created":1000,"bytes":1}]""")) {
            val legacy = folder.newFolder(); val root = folder.newFolder()
            File(legacy, "index.json").writeText(index); File(legacy, "$id.json").writeText("kept")
            val cache = HistoryPageCache(root, legacyRoot = legacy)
            cache.save(page, HistoryQuery(sensor, window, HistoryMode.DENSE), window, scope, 1000)
            assertEquals(page, cache.read(cache.candidates(scope, sensor, 1000).single(), sensor)!!.page)
            assertEquals(index, File(legacy, "index.json").readText()); assertEquals("kept", File(legacy, "$id.json").readText())
            // The failed import is not attempted again by the next process.
            assertTrue(File(root, "imported-v3").isFile)
            assertEquals(1, HistoryPageCache(root, legacyRoot = legacy).candidates(scope, sensor, 1000).size)
        }
    }

    @Test fun `sweep deletes other sessions and removed sensors with their previews and keeps the rest`() = runBlocking {
        val root = folder.newFolder(); val cache = HistoryPageCache(root)
        val otherSensor = "FA:00:00:00:00:02"; val otherScope = HistoryPageCache.hash("signed-out-session")
        val plot = HistoryPlot(window, samples = mapOf("t" to listOf(HistorySample(200, 20.0, 0))),
            statistics = mapOf("t" to HistoryStatistics(20.0, 20.0, 20.0)), coverage = listOf(window), complete = true, readings = 1)
        for ((session, id) in listOf(scope to sensor, scope to otherSensor, otherScope to sensor)) {
            cache.save(page.copy(sensor = id), HistoryQuery(id, window, HistoryMode.DENSE), window, session, 1000)
            cache.previews.save(session, id, "key", plot)
        }
        File(root, "imported-v3").writeText("1")
        cache.retain(scope, setOf(sensor))
        for (archive in listOf(cache, HistoryPageCache(root))) {
            assertEquals(page, archive.read(archive.candidates(scope, sensor, 1000).single(), sensor)!!.page)
            assertTrue(archive.candidates(scope, otherSensor, 1000).isEmpty())
            assertTrue(archive.candidates(otherScope, sensor, 1000).isEmpty())
            assertNotNull(archive.previews.read(scope, sensor, "key", window))
            assertNull(archive.previews.read(scope, otherSensor, "key", window))
            assertNull(archive.previews.read(otherScope, sensor, "key", window))
        }
        assertEquals(1, root.walkTopDown().count { it.name == "index.json" })
        assertTrue(File(root, "imported-v3").isFile)
        // Signed out: nothing downloaded stays on the device.
        cache.retain(null, setOf(sensor))
        assertEquals(listOf("imported-v3"), root.walkTopDown().filter { it.isFile }.map { it.name }.toList())
        val absent = File(folder.newFolder(), "never-created")
        HistoryPageCache(absent).retain(scope, setOf(sensor))
        assertFalse(absent.exists())
    }

    @Test fun `sweep deletes interrupted preview writes of a kept sensor and keeps its preview`() = runBlocking {
        val root = folder.newFolder(); val cache = HistoryPageCache(root)
        val plot = HistoryPlot(window, samples = mapOf("t" to listOf(HistorySample(200, 20.0, 0))),
            statistics = mapOf("t" to HistoryStatistics(20.0, 20.0, 20.0)), coverage = listOf(window), complete = true, readings = 1)
        cache.previews.save(scope, sensor, "key", plot)
        val saved = root.walkTopDown().single { it.isFile && it.extension == "json" }
        // What a crash between writing and renaming leaves behind, in both naming forms.
        val interrupted = listOf(File(saved.parentFile, saved.name.removeSuffix("json") + "tmp"), File(saved.parentFile, saved.name + ".tmp"))
        interrupted.forEach { it.writeText(saved.readText()) }
        val unrelated = File(saved.parentFile, "unrelated.bin").apply { writeText("untouched") }
        cache.retain(scope, setOf(sensor))
        assertTrue(interrupted.none { it.exists() })
        assertEquals("untouched", unrelated.readText())
        assertNotNull(HistoryPageCache(root).previews.read(scope, sensor, "key", window))
    }

    @Test fun `a write that outlives its access cannot recreate an archive the sweep removed`() = runBlocking {
        val root = folder.newFolder(); val cache = HistoryPageCache(root)
        val plot = HistoryPlot(window, samples = mapOf("t" to listOf(HistorySample(200, 20.0, 0))),
            statistics = mapOf("t" to HistoryStatistics(20.0, 20.0, 20.0)), coverage = listOf(window), complete = true, readings = 1)
        var signedIn = true
        val permit = { if (!signedIn) throw HistoryFailure.Access() }
        val query = HistoryQuery(sensor, window, HistoryMode.DENSE)
        cache.save(page, query, window, scope, 1000, permit = permit)
        cache.previews.save(scope, sensor, "key", plot, permit)
        assertEquals(1, cache.candidates(scope, sensor, 1000).size)
        // The page was fetched while signed in; sign-out and its sweep finish before the write.
        val later = HistoryWindow(300, 400)
        val stream = HistoryStream(cache, { signedIn = false; cache.retain(null, emptySet()); HistoryPage(sensor, listOf(HistoryReading(400, "00", -50))) },
            clock = { 1_000_000L }, settleSeconds = 0, permit = permit)
        try {
            stream.read(sensor, later, scope, null) { _, _ -> }
            fail()
        } catch (_: HistoryFailure.Access) { }
        try { cache.previews.save(scope, sensor, "key", plot, permit); fail() } catch (_: HistoryFailure.Access) { }
        assertTrue(root.walkTopDown().none { it.isFile && it.extension == "json" })
    }

    @Test fun `sweep reaches pages still waiting in the old cache and removes the old copy`() = runBlocking {
        val legacy = folder.newFolder(); val root = File(folder.newFolder(), "never-opened")
        val signedOut = HistoryPageCache.hash("signed-out-session")
        val raw = Gson().toJson(HistoryPageCache.Cached(page))
        val entries = listOf(scope, signedOut).map { session ->
            val id = UUID.randomUUID().toString()
            File(legacy, "$id.json").writeText(raw)
            HistoryPageCache.Entry(id, session, HistoryPageCache.hash(sensor), HistoryMode.DENSE, 100, 200, 1000, raw.toByteArray().size.toLong())
        }
        File(legacy, "index.json").writeText(Gson().toJson(entries))
        HistoryPageCache(root, legacyRoot = legacy).retain(scope, setOf(sensor))
        assertFalse(legacy.exists())
        val reopened = HistoryPageCache(root, legacyRoot = legacy)
        assertEquals(page, reopened.read(reopened.candidates(scope, sensor, 1000).single(), sensor)!!.page)
        assertTrue(reopened.candidates(signedOut, sensor, 1000).isEmpty())
        assertEquals(1, root.walkTopDown().count { it.name == "index.json" })
    }

    @Test fun `clear keeps selected graph empty through polling gestures and timers until explicit sync`() = runTest {
        val controller = HistoryController(this, clock = { 200_000 + testScheduler.currentTime })
        var requests = 0
        val source: (HistoryWindow, HistoryRefresh) -> Flow<HistoryProgress> = { bounds, _ -> flow {
            requests++
            emit(HistoryProgress(HistoryPlot(bounds, mapOf("t" to listOf(HistorySample(bounds.until, 20.0, 0))),
                coverage = listOf(bounds), complete = true), 1f, 1, 0))
        } }
        try {
            controller.start(sensor, "key", window, source = source); runCurrent()
            assertEquals(1, requests)
            controller.clear()
            repeat(5) {
                controller.start(sensor, "key", window, source = source)
                controller.interaction(true); controller.move(150.0, 200.0); controller.interaction(false)
                advanceTimeBy(60_001); runCurrent()
            }
            assertEquals(sensor, controller.state.value.sensor)
            assertEquals(window, controller.state.value.timeline)
            assertTrue(controller.state.value.groups("t").isEmpty())
            assertNull(controller.state.value.progress)
            assertEquals(1, requests)
            controller.refresh(); advanceTimeBy(201); runCurrent()
            assertEquals(2, requests)
            assertFalse(controller.state.value.groups("t").isEmpty())
        } finally { controller.stop() }
    }

    @Test fun `clear awaits cancelled producer before files can be deleted`() = runTest {
        val controller = HistoryController(this, clock = { 200_000 })
        var producerFinished = false
        controller.start(sensor, "key", window) { _, _ -> flow {
            try { awaitCancellation() } finally {
                withContext(NonCancellable) { delay(50); producerFinished = true }
            }
        } }
        runCurrent()
        controller.clear()
        assertTrue(producerFinished)
        controller.stop()
    }
}
