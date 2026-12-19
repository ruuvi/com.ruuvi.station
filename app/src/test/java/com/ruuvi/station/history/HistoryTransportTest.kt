package com.ruuvi.station.history

import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.net.InetSocketAddress
import java.net.URLDecoder

class HistoryTransportTest {
    @Test fun `a skipped future request never gains coverage from another response clock`() = runBlocking {
        val clock = org.mockito.kotlin.mock<HistoryClock>()
        org.mockito.kotlin.whenever(clock.serverMillis(org.mockito.kotlin.any())).thenReturn(1000L, 1000L, 10000L)
        val client = org.mockito.kotlin.mock<okhttp3.OkHttpClient>()
        val page = HistoryTransport(client, clock).load(HistoryQuery("FA:00:00:00:00:01", HistoryWindow(5, 10), HistoryMode.DENSE),
            "https://synthetic.invalid/", "synthetic")
        assertTrue(page.readings.isEmpty()); assertTrue(page.checkedUntil!! < 5)
        org.mockito.kotlin.verifyNoInteractions(client)
    }

    private val sensor = "FA:00:00:00:00:01"
    @Test fun `real HTTP transport uses existing GET pagination contract and sensor owner allowance`() = runBlocking {
        val requests = mutableListOf<Map<String, String>>()
        val server = ServerSocket(0)
        val worker = thread(isDaemon = true) {
            repeat(2) { server.accept().use { socket ->
                val input = socket.getInputStream().bufferedReader()
                val requestLine = input.readLine()
                val uri = java.net.URI(requestLine.split(' ')[1])
                val headers = mutableMapOf<String,String>()
                while (true) { val line = input.readLine() ?: break; if (line.isEmpty()) break
                    headers[line.substringBefore(':').lowercase()] = line.substringAfter(':').trim()
                }
                synchronized(requests) { requests += uri.rawQuery.split('&').associate {
                    val pair = it.split('=', limit=2); URLDecoder.decode(pair[0], "UTF-8") to URLDecoder.decode(pair[1], "UTF-8")
                } + ("authorization" to headers.getValue("authorization")) }
                val body = if (uri.path == "/get") """{"result":"success","data":{"sensor":"$sensor","measurements":[{"timestamp":10,"data":"05ff","rssi":null}]}}"""
                    else """{"result":"success","data":{"sensors":[{"sensor":"$sensor","subscription":{"maxHistoryDays":1096}}]}}"""
                val bytes=body.toByteArray()
                socket.getOutputStream().apply {
                    write("HTTP/1.1 200 OK\r\nDate: Fri, 18 Dec 2026 12:00:00 GMT\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                    write(bytes); flush()
                }
            } }
        }
        try {
            val endpoint = "http://127.0.0.1:${server.localPort}/"
            val transport = HistoryTransport()
            assertEquals(1096,transport.allowance(sensor, endpoint,"synthetic"))
            val page = transport.load(HistoryQuery(sensor,HistoryWindow(10,10),HistoryMode.SPARSE), endpoint,"synthetic")
            assertEquals(1,page.readings.size); assertNull(page.readings.single().rssi)
            assertNotNull(page.observedAtMillis)
            assertEquals(mapOf("sensor" to sensor,"since" to "9","until" to "10","limit" to "1500","sort" to "desc","mode" to "sparse", "authorization" to "Bearer synthetic"),requests.last())
        } finally { server.close(); worker.join(1000) }
    }
    @Test fun `allowance retains custom owner days and rejects malformed or overflowing values`() = runBlocking {
        val values = listOf("-1", "1.5", "\"92\"", "null", "0", "92", "100000", "2147483648")
        val server = ServerSocket(0)
        val worker = thread(isDaemon = true) {
            for (value in values) server.accept().use { socket ->
                val input = socket.getInputStream().bufferedReader()
                while (true) { val line = input.readLine() ?: break; if (line.isEmpty()) break }
                val bytes = """{"result":"success","data":{"sensors":[{"sensor":"$sensor","subscription":{"maxHistoryDays":$value}}]}}""".toByteArray()
                socket.getOutputStream().apply {
                    write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                    write(bytes); flush()
                }
            }
        }
        try {
            val endpoint = "http://127.0.0.1:${server.localPort}/"
            val transport = HistoryTransport()
            val results = values.map { try { transport.allowance(sensor, endpoint, "synthetic") } catch (_: HistoryFailure.Invalid) { null } }
            assertEquals(listOf(null, null, null, null, 0, 92, 100000, null), results)
        } finally { server.close(); worker.join(1000) }
    }
    @Test fun `malformed duplicate or out of window rows cannot mark coverage complete`() {
        val query = HistoryQuery(sensor,HistoryWindow(10,20),HistoryMode.DENSE)
        for (rows in listOf(listOf(HistoryReading(21,"00",null)),listOf(HistoryReading(10,"00",null),HistoryReading(10,"00",null)),listOf(HistoryReading(15,"garbage",null)))) {
            try { query.validate(HistoryPage(sensor, rows)); fail() } catch (_: HistoryFailure.Invalid) { }
        }
        assertEquals(12000L,HistoryTransport.retryAfter("12"))
        assertEquals(30000L,HistoryTransport.retryAfter("Thu, 01 Jan 1970 00:00:30 GMT",0))
    }
}
