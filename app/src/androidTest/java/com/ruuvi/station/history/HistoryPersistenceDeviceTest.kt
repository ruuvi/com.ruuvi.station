package com.ruuvi.station.history

import androidx.test.platform.app.InstrumentationRegistry
import com.google.gson.JsonParser
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Run against a minified release too: JVM/debug tests cannot catch R8 schema changes. */
class HistoryPersistenceDeviceTest {
    @Test fun cacheUpgradeReadWriteClearAndRestart() = runBlocking {
        val root = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,
            "synthetic-release-persistence-${UUID.randomUUID()}").apply { mkdirs() }
        val sensor = "FA:00:00:00:00:01"
        val scope = HistoryPageCache.hash("synthetic-release-session")
        val key = HistoryPageCache.hash(sensor)
        val dir = File(File(root, HistoryPageCache.hash(scope)), key).apply { mkdirs() }
        val id = UUID.randomUUID().toString()
        // Literal fixture from the pre-fix release's schema, with synthetic data only.
        val raw = """{"a":{"a":"$sensor","b":[{"a":200,"b":"00","c":-50}]}}"""
        File(dir, "$id.json").writeText(raw)
        File(dir, "index.json").writeText("""[{"a":"$id","b":"$scope","c":"$key","d":"q","e":100,"f":200,"g":1000,"h":${raw.toByteArray().size}}]""")
        try {
            val window = HistoryWindow(100, 200)
            val page = HistoryPage(sensor, listOf(HistoryReading(200, "00", -50)))
            val cache = HistoryPageCache(root)
            val entry = cache.candidates(scope, sensor, 1000).single()
            assertEquals(HistoryMode.DENSE, entry.mode)
            assertEquals(window, entry.window)
            assertEquals(page, cache.read(entry, sensor)!!.page)
            cache.save(page, HistoryQuery(sensor, window, HistoryMode.DENSE), window, scope, 1000)
            val index = JsonParser.parseString(File(dir, "index.json").readText()).asJsonArray[0].asJsonObject
            assertEquals(setOf("id", "scope", "sensor", "mode", "lower", "upper", "created", "bytes", "coverageVersion"), index.keySet())
            assertEquals("DENSE", index["mode"].asString)
            // The legacy fixture has no version; a new write records confirmed coverage.
            assertEquals(1, index["coverageVersion"].asInt)
            val saved = JsonParser.parseString(File(dir, "${index["id"].asString}.json").readText()).asJsonObject
            assertEquals(setOf("page"), saved.keySet())
            assertEquals(setOf("sensor", "readings"), saved["page"].asJsonObject.keySet())
            assertEquals(setOf("timestamp", "data", "rssi"), saved["page"].asJsonObject["readings"].asJsonArray[0].asJsonObject.keySet())
            val reopened = HistoryPageCache(root)
            assertEquals(page, reopened.read(reopened.candidates(scope, sensor, 1000).single(), sensor)!!.page)
            val previewKey = "synthetic-preview"
            cache.previews.save(scope, sensor, previewKey, HistoryPlot(window,
                samples = mapOf("t" to listOf(HistorySample(200, 20.0, 0))),
                statistics = mapOf("t" to HistoryStatistics(20.0, 20.0, 20.0)), coverage = listOf(window), complete = true, readings = 1))
            assertEquals(20.0, HistoryPageCache(root).previews.read(scope, sensor, previewKey, window)!!.samples["t"]!!.single().value, 0.0)
            File(dir, "index.json").writeText("broken")
            HistoryPageCache(root).remove(scope, sensor)
            assertTrue(HistoryPageCache(root).candidates(scope, sensor, 1000).isEmpty())
            assertNull(HistoryPageCache(root).previews.read(scope, sensor, previewKey, window))
        } finally { root.deleteRecursively() }
    }
}
