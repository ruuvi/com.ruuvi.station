package com.ruuvi.station.history

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

/** No HTTP/body logging, cookies or disk HTTP cache. Cancellation cancels the actual OkHttp call. */
class HistoryTransport(private val client: OkHttpClient = OkHttpClient.Builder()
    .callTimeout(35, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build(),
    val clock: HistoryClock = HistoryClock(),
    private val ioDispatcher: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.IO) {
    private data class Reply(val json: JsonObject, val serverMillis: Long?)
    private data class Body(val bytes: ByteArray, val serverMillis: Long?)

    suspend fun load(query: HistoryQuery, endpoint: String, token: String): HistoryPage = withContext(ioDispatcher) {
        if (clock.serverMillis(endpoint) == null) allowance(query.sensor, endpoint, token)
        var actual = bounded(query, endpoint) ?: return@withContext futurePage(query)
        var wire = wireQuery(actual)
        val reply = try { fetch(wire, endpoint, token) } catch (error: HistoryFailure.Http) {
            // Retry a 400 only when this response actually shortened the estimate.
            if (error.status != 400) throw error
            val corrected = bounded(query, endpoint) ?: return@withContext futurePage(query)
            if (corrected.window.until >= actual.window.until) throw error
            actual = corrected; wire = wireQuery(actual)
            fetch(wire, endpoint, token)
        }
        HistoryDiagnostics.measure("response_validate") {
            val page = decodePage(reply.json)
            wire.validate(page)
            // This response's Date belongs to these rows. A concurrent request can move the
            // shared clock again, but cannot prove that this page checked a later second.
            val upper = minOf(actual.window.until, reply.serverMillis?.div(1000) ?: actual.window.until)
            val result = page.copy(readings = page.readings.filter { it.timestamp in actual.window && it.timestamp <= upper },
                checkedUntil = upper, observedAtMillis = reply.serverMillis)
            query.validate(result); result
        }
    }
    private fun bounded(query: HistoryQuery, endpoint: String): HistoryQuery? {
        val now = clock.serverMillis(endpoint)?.div(1000)
            ?: throw IOException("Cloud history server time is unavailable")
        val until = minOf(query.window.until, now)
        return if (query.window.since > until) null else query.copy(window = HistoryWindow(query.window.since, until))
    }
    private fun futurePage(query: HistoryQuery) = HistoryPage(query.sensor, emptyList(),
        checkedUntil = query.window.since - 1) // No GET ran: no second of this window was checked.
    private fun wireQuery(query: HistoryQuery) = if (query.window.since == query.window.until)
        query.copy(window = HistoryWindow(maxOf(0, query.window.since - 1), query.window.until)) else query
    private suspend fun fetch(query: HistoryQuery, endpoint: String, token: String) = HistoryDiagnostics.measure("http") {
        request(endpoint, "get", token, mapOf("sensor" to query.sensor, "since" to query.window.since.toString(),
            "until" to query.window.until.toString(), "limit" to HistoryQuery.PAGE_SIZE.toString(),
            "sort" to "desc", "mode" to query.mode.name.lowercase()))
    }
    private fun decodePage(json: JsonObject): HistoryPage = try {
        val data = json.getAsJsonObject("data")
        val rows = data.getAsJsonArray("measurements").map { item ->
            val row = item.asJsonObject
            HistoryReading(integer(row.get("timestamp")), string(row.get("data")), rssi(row.get("rssi")))
        }
        HistoryPage(string(data.get("sensor")), rows)
    } catch (_: Exception) { throw HistoryFailure.Invalid() }
    private fun rssi(value: JsonElement?): Int? {
        if (value == null || value.isJsonNull) return null
        val number = integer(value)
        if (number !in -128..127) throw HistoryFailure.Invalid()
        return number.toInt()
    }
    suspend fun allowance(sensor: String, endpoint: String, token: String): Int = withContext(ioDispatcher) {
        val json = request(endpoint, "sensors-dense", token, mapOf("sensor" to sensor, "measurements" to "false", "alerts" to "false", "sharedToMe" to "true", "sharedToOthers" to "false")).json
        try {
            val sensors = json.getAsJsonObject("data").getAsJsonArray("sensors")
            val item = sensors.firstOrNull { it.asJsonObject.get("sensor").asString.equals(sensor, true) } ?: throw HistoryFailure.Access()
            val days = integer(item.asJsonObject.getAsJsonObject("subscription").get("maxHistoryDays"))
            if (days < 0 || days > Int.MAX_VALUE) throw HistoryFailure.Invalid()
            // Keep the owner's full retention policy. Access clamps only graph selection.
            days.toInt()
        } catch (e: HistoryFailure.Access) { throw e }
        catch (_: Exception) { throw HistoryFailure.Invalid() }
    }
    private fun integer(value: JsonElement): Long = value.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
        ?.asString?.toLongOrNull() ?: throw HistoryFailure.Invalid()
    private fun string(value: JsonElement): String = value.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
        ?.asString ?: throw HistoryFailure.Invalid()
    private suspend fun request(endpoint: String, route: String, token: String, parameters: Map<String, String>): Reply {
        val url = endpoint.toHttpUrl().newBuilder().addPathSegment(route)
        parameters.forEach { (key, value) -> url.addQueryParameter(key, value) }
        val request = Request.Builder().url(url.build()).header("Authorization", "Bearer $token")
            .header("Accept", "application/json").build()
        val body = receive(request, endpoint)
        return try {
            val parsed = JsonParser.parseString(body.bytes.toString(Charsets.UTF_8)).asJsonObject
            if (parsed.get("result")?.asString != "success") throw HistoryFailure.Invalid()
            Reply(parsed, body.serverMillis)
        } catch (_: Exception) { throw HistoryFailure.Invalid() }
    }
    private suspend fun receive(request: Request, endpoint: String): Body = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWith(Result.failure(e))
            }
            override fun onResponse(call: Call, response: Response) {
                val result = runCatching { response.use { readBody(it, endpoint) } }
                if (continuation.isActive) continuation.resumeWith(result)
            }
        })
    }
    private fun readBody(response: Response, endpoint: String): Body {
        val serverMillis = clock.observe(endpoint, response.header("Date")) ?: clock.serverMillis(endpoint)
        if (response.code != 200) throw HistoryFailure.Http(response.code, retryAfter(response.header("Retry-After"),
            serverMillis ?: clock.serverMillis(endpoint) ?: System.currentTimeMillis()))
        val body = response.body
        if (body.contentLength() > MAX_BYTES) throw HistoryFailure.Invalid()
        val bytes = body.byteStream().use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val size = input.read(buffer)
                if (size < 0) break
                if (output.size() + size > MAX_BYTES) throw HistoryFailure.Invalid()
                output.write(buffer, 0, size)
            }
            output.toByteArray()
        }
        return Body(bytes, serverMillis)
    }
    companion object {
        private const val MAX_BYTES = 4 * 1024 * 1024
        fun retryAfter(value: String?, now: Long = System.currentTimeMillis()): Long? {
            if (value == null) return null
            value.toDoubleOrNull()?.takeIf { it.isFinite() }?.let {
                return (it.coerceIn(0.0, Long.MAX_VALUE.toDouble() / 1000) * 1000).toLong()
            }
            return runCatching {
                val format = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US)
                format.timeZone = TimeZone.getTimeZone("GMT")
                format.parse(value)?.time?.minus(now)?.coerceAtLeast(0)
            }.getOrNull()
        }
    }
}
