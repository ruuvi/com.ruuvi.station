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
