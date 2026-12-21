package com.ruuvi.station.history

import com.google.gson.Gson
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.toList
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HistoryClockTest {
    @get:Rule val folder = TemporaryFolder()
    private val sensor = "FA:00:00:00:00:01"
    private val endpoint = "https://synthetic.invalid/"
    private val scope = HistoryPageCache.hash("synthetic-clock-session")
    private val local: HistoryLocalLoad = { _, _ -> HistoryLocalPage(emptyList(), null) }
    private val decode: HistoryDecode = { mapOf("t" to 20.0) }
    private fun date(seconds: Long) = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US)
        .apply { timeZone = TimeZone.getTimeZone("GMT") }.format(Date(seconds * 1000))

    private class Backend(var now: Long = 1_800_000_000L) : Interceptor {
        val requests = mutableListOf<HistoryWindow>()
        var allowances = 0
        var includeDate = true
        override fun intercept(chain: Interceptor.Chain): Response {
            val request = chain.request()
            var code = 200
            val body = if (request.url.encodedPath == "/sensors-dense") {
                allowances++
                """{"result":"success","data":{"sensors":[{"sensor":"FA:00:00:00:00:01","subscription":{"maxHistoryDays":1096}}]}}"""
            } else {
                val since = request.url.queryParameter("since")!!.toLong()
                val until = request.url.queryParameter("until")!!.toLong()
                requests += HistoryWindow(since, until)
                if (since > now) { code = 400; "{}" } else {
                    val rows = (minOf(until, now) downTo since).take(1500).joinToString(",") {
                        """{"timestamp":$it,"data":"00","rssi":null}"""
                    }
                    """{"result":"success","data":{"sensor":"FA:00:00:00:00:01","measurements":[$rows]}}"""
                }
            }
            return Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("fixture")
                .apply { if (includeDate) header("Date", SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US)
                    .apply { timeZone = TimeZone.getTimeZone("GMT") }.format(Date(now * 1000))) }
                .body(body.toResponseBody()).build()
        }
    }

    @Test fun `server clock ignores phone edits and uses independent origins`() {
        var elapsed = 1000L; var wall = 9_000_000_000_000L
        val clock = HistoryClock({ elapsed }, { wall })
        clock.observe(endpoint, date(1_800_000_000))
        assertEquals(1_800_000_000_000L, clock.nowMillis(endpoint))
        wall = 0; elapsed += 60_000
        assertEquals(1_800_000_060_000L, clock.nowMillis(endpoint))
        assertNull(clock.serverMillis("https://other.invalid/"))
        assertEquals(wall, clock.nowMillis("https://other.invalid/"))
        clock.observe(endpoint, "bad date")
        assertEquals(1_800_000_060_000L, clock.nowMillis(endpoint))
    }

    @Test fun `ordinary requests to the cloud keep the server clock and other hosts never move it`() {
        val backend = Backend(); val clock = HistoryClock({ 0 }, { 0 })
        val client = OkHttpClient.Builder().addInterceptor(clock.interceptor(endpoint)).addInterceptor(backend).build()
        fun get(url: String) = client.newCall(okhttp3.Request.Builder().url(url).build()).execute().close()
        get("https://elsewhere.invalid/sensors-dense")
        assertNull(clock.serverMillis(endpoint)); assertNull(clock.serverMillis("https://elsewhere.invalid/"))
        get("${endpoint}sensors-dense")
        assertEquals(backend.now * 1000, clock.serverMillis(endpoint))
    }

    @Test fun `a retry date is measured against the server clock even when the phone is a day ahead`() = runBlocking {
        val server = 1_800_000_000L
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(429).message("fixture")
                .header("Date", date(server)).header("Retry-After", date(server + 30)).body("{}".toResponseBody()).build()
        }.build()
        val transport = HistoryTransport(client, HistoryClock({ 0 }, { (server + 86400) * 1000 }))
        try { transport.allowance(sensor, endpoint, "synthetic"); fail("Expected the throttled response") }
        catch (error: HistoryFailure.Http) { assertEquals(30_000L, error.retryAfterMillis) }
    }

    @Test fun `HTTP date parsing is independent of Buddhist locale and timezone`() {
        val oldLocale = Locale.getDefault(); val oldZone = TimeZone.getDefault()
        try {
            Locale.setDefault(Locale("th", "TH")); TimeZone.setDefault(TimeZone.getTimeZone("Asia/Bangkok"))
            val clock = HistoryClock({ 0 }, { 0 })
            clock.observe(endpoint, "Fri, 18 Dec 2026 12:00:00 GMT")
            assertEquals(1_797_595_200_000L, clock.serverMillis(endpoint))
        } finally { Locale.setDefault(oldLocale); TimeZone.setDefault(oldZone) }
    }

    @Test fun `ahead phone initial download clamps coverage and future requests never hit GET`() = runBlocking {
        val backend = Backend(); val clock = HistoryClock({ 0 }, { (backend.now + 180) * 1000 })
        val transport = HistoryTransport(OkHttpClient.Builder().addInterceptor(backend).build(), clock)
        val query = HistoryQuery(sensor, HistoryWindow(backend.now - 10, backend.now + 180), HistoryMode.DENSE)
        val ranges = mutableListOf<HistoryWindow>()
        HistoryPageLoader({ transport.load(it, endpoint, "synthetic") }).pages(query) { _, _, checked -> ranges += checked }
        assertEquals(1, backend.allowances)
        assertTrue(backend.requests.all { it.until <= backend.now })
        assertTrue(ranges.all { it.until <= backend.now })
        val calls = backend.requests.size
        HistoryPageLoader({ transport.load(it, endpoint, "synthetic") }).pages(
            query.copy(window = HistoryWindow(backend.now + 1, backend.now + 180))) { _, _, _ -> fail("Future coverage") }
        assertEquals(calls, backend.requests.size)
    }

    @Test fun `behind phone and later clock edits still fetch only the unsettled tail`() = runBlocking {
        val backend = Backend(); var elapsed = 0L; var wall = (backend.now - 86400) * 1000
        val clock = HistoryClock({ elapsed }, { wall })
        val transport = HistoryTransport(OkHttpClient.Builder().addInterceptor(backend).build(), clock)
        transport.allowance(sensor, endpoint, "synthetic")
        val cache = HistoryPageCache(folder.newFolder())
        fun stream() = HistoryStream(cache, { transport.load(it, endpoint, "synthetic") }, { clock.nowMillis(endpoint) })
        val first = HistoryWindow(backend.now - 1000, clock.nowMillis(endpoint) / 1000)
        stream().snapshots(HistoryRequest(sensor, first, listOf("t"), scope, "v"), null, local, decode).last()
        val oldEnd = backend.now; backend.requests.clear()
        backend.now += 60; elapsed += 60_000; wall += 10 * 365 * 86400_000L
        val next = HistoryWindow(first.since, clock.nowMillis(endpoint) / 1000)
        val result = stream().snapshots(HistoryRequest(sensor, next, listOf("t"), scope, "v"), null, local, decode).last()
        assertTrue(result.plot.complete); assertFalse(result.plot.statisticsPartial)
        assertEquals(1061L, result.plot.readings)
        // The archive ends where readings had settled; neither phone clock moves that point.
        assertEquals(listOf(HistoryWindow(oldEnd - HistoryRefresh.SETTLE_SECONDS + 1, backend.now)), backend.requests)
        backend.requests.clear()
        stream().snapshots(HistoryRequest(sensor, next, listOf("t"), scope, "v"), null, local, decode).last()
        assertEquals(listOf(HistoryWindow(backend.now - HistoryRefresh.SETTLE_SECONDS + 1, backend.now)), backend.requests)
    }

    @Test fun `a response earlier than the clock estimate archives nothing past its own settled time`() = runBlocking {
        val backend = Backend(); val clock = HistoryClock({ 0 }, { 0 })
        // The estimate runs two seconds ahead of the server that answers the page.
        clock.observe(endpoint, date(backend.now + 2))
        val transport = HistoryTransport(OkHttpClient.Builder().addInterceptor(backend).build(), clock)
        val cache = HistoryPageCache(folder.newFolder())
        fun stream() = HistoryStream(cache, { transport.load(it, endpoint, "synthetic") }, { clock.nowMillis(endpoint) })
        val window = HistoryWindow(backend.now - 1000, backend.now + 2)
        stream().snapshots(HistoryRequest(sensor, window, listOf("t"), scope, "v"), null, local, decode).last()
        // The response moved the clock back before anything was saved.
        val settled = backend.now - HistoryRefresh.SETTLE_SECONDS
        assertEquals(settled, cache.candidates(scope, sensor, clock.nowMillis(endpoint)).maxOf { it.upper })
        backend.requests.clear()
        stream().snapshots(HistoryRequest(sensor, window, listOf("t"), scope, "v"), null, local, decode).last()
        assertEquals(listOf(HistoryWindow(settled + 1, backend.now)), backend.requests)
    }

    @Test fun `successful response checks only its own server time and leaves the future tail missing`() = runBlocking {
        val backend = Backend(); val clock = HistoryClock({ 0 }, { 0 })
        clock.observe(endpoint, date(backend.now + 120))
        val transport = HistoryTransport(OkHttpClient.Builder().addInterceptor(backend).build(), clock)
        val window = HistoryWindow(backend.now - 20, backend.now + 120)
        val query = HistoryQuery(sensor, window, HistoryMode.DENSE)
        val page = transport.load(query, endpoint, "synthetic")
        assertEquals(backend.now, page.checkedUntil)
        assertEquals(21, page.readings.size)
        val ranges = HistoryRanges()
        clock.observe(endpoint, date(backend.now + 120))
        HistoryPageLoader({ transport.load(it, endpoint, "synthetic") }).pages(query) { _, _, covered -> ranges.insert(covered) }
        assertEquals(listOf(HistoryWindow(backend.now + 1, window.until)), ranges.missing(window))
    }

    @Test fun `missing server Date refuses GET without trusting phone time`() = runBlocking {
        val backend = Backend().apply { includeDate = false }
        val transport = HistoryTransport(OkHttpClient.Builder().addInterceptor(backend).build(), HistoryClock({ 0 }, { 0 }))
        try {
            transport.load(HistoryQuery(sensor, HistoryWindow(1, 10), HistoryMode.DENSE), endpoint, "synthetic")
            fail("Expected an unavailable server clock")
        } catch (_: IOException) { }
        assertTrue(backend.requests.isEmpty())
    }

    @Test fun `400 time correction skips future interval but unrelated 400 is not retried`() = runBlocking {
        val backend = Backend(); val clock = HistoryClock({ 0 }, { 0 })
        clock.observe(endpoint, date(backend.now + 180))
        val transport = HistoryTransport(OkHttpClient.Builder().addInterceptor(backend).build(), clock)
        val result = transport.load(HistoryQuery(sensor, HistoryWindow(backend.now + 90, backend.now + 180), HistoryMode.DENSE), endpoint, "synthetic")
        assertTrue(result.readings.isEmpty()); assertTrue(result.checkedUntil!! < backend.now + 90)
        assertEquals(1, backend.requests.size)
        var calls = 0
        val failing = HistoryTransport(OkHttpClient.Builder().addInterceptor { chain ->
            calls++
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(400).message("fixture")
                .header("Date", date(backend.now)).body("{}".toResponseBody()).build()
        }.build(), clock)
        try {
            failing.load(HistoryQuery(sensor, HistoryWindow(backend.now - 10, backend.now), HistoryMode.DENSE), endpoint, "synthetic")
            fail()
        } catch (error: HistoryFailure.Http) { assertEquals(400, error.status) }
        assertEquals(1, calls)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun `initial time correction keeps cached plot and requests a silent restart`() = runTest {
        var restarts = 0
        val controller = HistoryController(this, onClockChanged = { restarts++ }, clock = { 400_000 })
        try {
            controller.start(sensor, "provisional", HistoryWindow(1, 500)) { window, _ -> flow {
                emit(HistoryProgress(HistoryPlot(window, mapOf("t" to listOf(HistorySample(200, 20.0, 0))),
                    coverage = listOf(HistoryWindow(1, 200))), 0f, 0, 1, preview = true))
                throw HistoryFailure.ClockChanged()
            } }
            runCurrent()
            assertEquals(1, restarts)
            assertEquals(0L, controller.state.value.error)
            assertFalse(controller.state.value.failed)
            assertNull(controller.state.value.progress)
            assertEquals(1, controller.state.value.groups("t").flatten().size)
            controller.start(sensor, "anchored", HistoryWindow(1, 400), preview = HistoryController.Preview(preserve = true)) { window, _ -> flow {
                emit(HistoryProgress(HistoryPlot(window, complete = true), 1f, 0, 1))
            } }
            assertEquals(1, controller.state.value.groups("t").flatten().size)
            runCurrent()
            assertEquals(HistoryWindow(1, 400), controller.state.value.timeline)
        } finally { controller.stop() }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun `clock phases reuse the same instant cached graph preview`() = runTest {
        val previews = HistoryPreviewStore(folder.newFolder())
        val window = HistoryWindow(100, 200)
        previews.save(scope, sensor, "stable", HistoryPlot(window,
            samples = mapOf("t" to listOf(HistorySample(150, 20.0, 0))),
            coverage = listOf(window), complete = true))
        val controller = HistoryController(this, previews, clock = { 200_000 })
        try {
            for (phase in listOf("provisional", "server")) {
                controller.start(sensor, phase, window, preview = HistoryController.Preview(scope, "stable")) { _, _ -> flow {
                    kotlinx.coroutines.awaitCancellation()
                } }
                // Available synchronously, before a coroutine, disk replay or network request.
                assertEquals(1, controller.state.value.groups("t").flatten().size)
                controller.stop()
            }
        } finally { controller.stop() }
    }

    private fun legacy(root: File, window: HistoryWindow, timestamps: List<Long>) {
        val sensorKey = HistoryPageCache.hash(sensor)
        val directory = File(File(root, HistoryPageCache.hash(scope)), sensorKey).apply { mkdirs() }
        val id = UUID.randomUUID().toString()
        val raw = Gson().toJson(HistoryPageCache.Cached(HistoryPage(sensor, timestamps.map { HistoryReading(it, "00", null) })))
        File(directory, "$id.json").writeText(raw)
        val entry = """{"id":"$id","scope":"$scope","sensor":"$sensorKey","mode":"DENSE","lower":${window.since},"upper":${window.until},"created":9999999999999,"bytes":${raw.toByteArray().size}}"""
        val index = File(directory, "index.json")
        index.writeText(if (index.exists()) index.readText().dropLast(1) + ",$entry]" else "[$entry]")
    }

    @Test fun `legacy future coverage is repaired once without redownloading older pages`() = runBlocking {
        val root = folder.newFolder()
        legacy(root, HistoryWindow(1, 99), listOf(99, 1))
        legacy(root, HistoryWindow(100, 300), listOf(200, 100))
        legacy(root, HistoryWindow(301, 500), emptyList())
        val cache = HistoryPageCache(root)
        val entries = cache.candidates(scope, sensor, 400_000)
        assertEquals(listOf(HistoryWindow(1, 99), HistoryWindow(100, 200)), entries.map { it.window }.sortedBy { it.since })
        assertEquals(4, entries.sumOf { cache.read(it, sensor)!!.page.readings.size })
        val calls = mutableListOf<HistoryWindow>()
        val stream = HistoryStream(cache, { q ->
            calls += q.window
            HistoryPage(sensor, listOf(HistoryReading(q.window.since, "00", null)), q.window.until)
        }, { 400_000 }, settleSeconds = 0)
        val result = stream.snapshots(HistoryRequest(sensor, HistoryWindow(1, 400), listOf("t"), scope, "v"), null, local, decode).last()
        assertEquals(listOf(HistoryWindow(201, 400)), calls)
        assertEquals(5L, result.plot.readings)
        val reopened = HistoryPageCache(root)
        val ranges = HistoryRanges().also { r -> reopened.candidates(scope, sensor, 400_000).forEach { r.insert(it.window) } }
        assertTrue(ranges.missing(HistoryWindow(1, 400)).isEmpty())
        assertTrue(reopened.candidates(scope, sensor, 0).isNotEmpty()) // Phone correction never hides files.
    }

    @Test fun `later cached reading never validates an older request future tail`() = runBlocking {
        val root = folder.newFolder()
        legacy(root, HistoryWindow(1, 300), listOf(200, 100))
        legacy(root, HistoryWindow(301, 500), listOf(500, 400))
        val entries = HistoryPageCache(root).candidates(scope, sensor, 600_000)
        val ranges = HistoryRanges().also { coverage -> entries.forEach { coverage.insert(it.window) } }
        assertEquals(listOf(HistoryWindow(201, 300)), ranges.missing(HistoryWindow(1, 500)))
        assertEquals(2, entries.size)
    }

    @Test fun `offline failure retains repaired legacy readings in visible preview`() = runBlocking {
        val root = folder.newFolder(); legacy(root, HistoryWindow(1, 300), listOf(200, 100))
        val updates = mutableListOf<HistoryProgress>()
        val stream = HistoryStream(HistoryPageCache(root), { throw HistoryFailure.Http(400) }, { 400_000 })
        try { stream.snapshots(HistoryRequest(sensor, HistoryWindow(1, 400), listOf("t"), scope, "v"), null, local, decode).toList(updates); fail() }
        catch (_: HistoryFailure.Http) { }
        assertTrue(updates.any { it.plot.readings == 2L })
    }

    @Test fun `an immediate failure drains the cached plot even while its collector is busy`() = runBlocking {
        val root = folder.newFolder(); legacy(root, HistoryWindow(1, 300), listOf(200, 100))
        val started = kotlinx.coroutines.CompletableDeferred<Unit>()
        val failed = kotlinx.coroutines.CompletableDeferred<Unit>()
        val updates = mutableListOf<HistoryProgress>()
        val stream = HistoryStream(HistoryPageCache(root), {
            started.await(); failed.complete(Unit); throw HistoryFailure.Http(400)
        }, { 400_000 })
        try {
            stream.snapshots(HistoryRequest(sensor, HistoryWindow(1, 400), listOf("t"), scope, "v"),
                null, { range, cursor -> started.await(); local(range, cursor) }, decode,
                previewKey = null, initialLocal = { HistoryPlot(HistoryWindow(1, 400)) })
                .historyFlowOn(kotlinx.coroutines.Dispatchers.IO) // The repository also crosses a background boundary.
                .collect { update ->
                    updates += update
                    if (updates.size == 1) {
                        started.complete(Unit)
                        failed.await()
                        kotlinx.coroutines.delay(50)
                    }
                }
            fail("The network failure still has to reach the caller")
        } catch (_: HistoryFailure.Http) { }
        assertEquals(0L, updates.first().plot.readings)
        assertEquals(2L, updates.last().plot.readings)
    }

    @Test fun `export never saves or consumes unconfirmed future coverage`() = runBlocking {
        val cache = HistoryPageCache(folder.newFolder())
        val stream = HistoryStream(cache, { q ->
            HistoryPage(sensor, if (q.window.since <= 200) listOf(HistoryReading(200, "00", null)) else emptyList(), 200)
        }, { 200_000 }, settleSeconds = 0)
        val ranges = mutableListOf<HistoryWindow>()
        stream.read(sensor, HistoryWindow(200, 400), scope, null) { _, range -> ranges += range }
        assertEquals(listOf(HistoryWindow(200, 200)), ranges)
        assertEquals(200L, cache.candidates(scope, sensor, 200_000).single().upper)
        ranges.clear()
        stream.read(sensor, HistoryWindow(201, 400), scope, null) { _, range -> ranges += range }
        assertTrue(ranges.isEmpty())
    }
}
