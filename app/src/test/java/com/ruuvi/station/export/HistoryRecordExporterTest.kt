package com.ruuvi.station.export

import android.app.Application
import android.content.Context
import androidx.core.content.FileProvider
import com.raizlabs.android.dbflow.config.FlowManager
import com.ruuvi.station.database.tables.TagSensorReading
import com.ruuvi.station.history.HistoryFailure
import com.ruuvi.station.history.HistoryWindow
import com.ruuvi.station.history.ProgressiveHistoryRepository
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.Date
import java.util.zip.ZipFile

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class HistoryRecordExporterTest {
    @Test fun `expiry removes completed and process death leftovers preserving recent shares`() {
        directory.mkdirs()
        val now = System.currentTimeMillis()
        fun make(name: String, age: Long): File = File(directory, java.util.UUID.randomUUID().toString()).apply {
            mkdir(); File(this, name).apply { writeText("synthetic"); setLastModified(now - age) }
        }
        val old = make("readings.csv", 8 * 86_400_000L)
        val recent = make("readings.xlsx", 86_400_000L)
        val pending = make("readings.csv.pending", 8 * 86_400_000L)
        val pendingXlsx = make("readings.xlsx.pending", 8 * 86_400_000L)
        val recentPending = make("readings.csv.pending", 1000)
        val unrelated = File(directory, "other").apply { mkdir(); File(this, "other.csv").writeText("keep") }
        pruneHistoryExports(directory, now)
        assertFalse(old.exists()); assertTrue(recent.exists()); assertFalse(pending.exists()); assertFalse(pendingXlsx.exists())
        assertTrue(recentPending.exists()); assertTrue(unrelated.exists())
    }

    private lateinit var context: Context
    private val history = mock<ProgressiveHistoryRepository>()
    private val preparator = mock<ExportDataPreparator>()
    private val access = ProgressiveHistoryRepository.Access("FA:00:00:00:00:01", "synthetic", "https://synthetic.invalid/", 1096, 2.0, 0.0, 0.0)
    private val window = HistoryWindow(0, 1096 * 86400L)
    private val columns = listOf(ExportColumn("Time"), ExportColumn("Temperature"))
    private val rows get() = listOf(TagSensorReading(ruuviTagId = access.sensor, createdAt = Date(1000), temperature = 20.0),
        TagSensorReading(ruuviTagId = access.sensor, createdAt = Date(2000), temperature = 21.0))
    private val directory get() = File(context.cacheDir, "export")
    private fun exporter() = HistoryRecordExporter(context, preparator, history, Dispatchers.Unconfined)
    private fun schema(name: String) = ExportDataPreparator.StreamingSchema(name, columns) { listOf(it.createdAt.time, it.temperature) }
    @Before fun setup() {
        context = RuntimeEnvironment.getApplication()
        FlowManager.init(context)
        // Robolectric creates a new cache directory for every test, but AndroidX keeps
        // provider roots in a process-wide static cache. Rebind them to this sandbox.
        FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }
            .let { (it.get(null) as MutableMap<*, *>).clear() }
        whenever(preparator.prepareStreamingExport(access.sensor)).thenReturn(schema("Synthetic Room"))
    }
    @After fun cleanup() { directory.deleteRecursively(); FlowManager.destroy() }

    @Test fun `completed CSV is shareable only after all pages with calibration and legacy filename`() = runBlocking {
        var pages = 0
        whenever(history.records(eq(access), eq(window), any())) doSuspendableAnswer { call ->
            val consume = call.getArgument<suspend (List<TagSensorReading>) -> Unit>(2)
            rows.forEach { consume(listOf(it)); pages++ }
        }
        val uri = exporter().export(access, window, false)
        assertEquals(2, pages); assertEquals("content", uri.scheme)
        val file = directory.walkTopDown().single { it.isFile }
        assertTrue(file.name.matches(Regex("Synthetic Room_[0-9]{8}T[0-9]{6}[+-][0-9]{4}\\.csv")))
        val contents = context.contentResolver.openInputStream(uri)!!.bufferedReader().use { it.readText() }
        assertEquals("Time,Temperature\n1000,22.0\n2000,23.0\n", contents)
    }
    @Test fun `completed spreadsheet has every streamed row and fallback sensor filename`() = runBlocking {
        whenever(preparator.prepareStreamingExport(access.sensor)).thenReturn(schema(""))
        whenever(history.records(eq(access), eq(window), any())) doSuspendableAnswer { call ->
            call.getArgument<suspend (List<TagSensorReading>) -> Unit>(2)(rows)
        }
        val uri = exporter().export(access, window, true)
        val file = directory.walkTopDown().single { it.isFile }
        assertTrue(file.name.startsWith(access.sensor + "_")); assertTrue(file.name.endsWith(".xlsx"))
        assertNotNull(context.contentResolver.openInputStream(uri)?.use { it.read() })
        ZipFile(file).use { zip ->
            val sheet = zip.getInputStream(zip.getEntry("xl/worksheets/sheet1.xml")).bufferedReader().use { it.readText() }
            assertEquals(3, Regex("<row ").findAll(sheet).count())
            assertTrue(sheet.contains("22.0")); assertTrue(sheet.contains("23.0"))
        }
    }
    @Test fun `failed or cancelled export removes partial files and never returns a share URI`() = runBlocking {
        for (xlsx in listOf(false, true)) {
            whenever(history.records(eq(access), eq(window), any())) doSuspendableAnswer { call ->
                call.getArgument<suspend (List<TagSensorReading>) -> Unit>(2)(rows)
                throw HistoryFailure.Access()
            }
            try { exporter().export(access, window, xlsx); fail("Refused export must not be shared") }
            catch (_: HistoryFailure.Access) { }
            assertTrue(directory.listFiles().orEmpty().isEmpty())
            val started = CompletableDeferred<Unit>()
            whenever(history.records(eq(access), eq(window), any())) doSuspendableAnswer { call ->
                call.getArgument<suspend (List<TagSensorReading>) -> Unit>(2)(rows)
                started.complete(Unit); awaitCancellation()
            }
            val task = async(Dispatchers.Unconfined) { exporter().export(access, window, xlsx) }
            started.await(); assertEquals(1, directory.listFiles().orEmpty().size)
            task.cancelAndJoin()
            assertTrue(task.isCancelled); assertTrue(directory.listFiles().orEmpty().isEmpty())
        }
    }
    @Test fun `access is rechecked after the final writer closes and refusal discards the file`() = runBlocking {
        whenever(history.records(eq(access), eq(window), any())) doSuspendableAnswer { call ->
            call.getArgument<suspend (List<TagSensorReading>) -> Unit>(2)(rows)
        }
        for (xlsx in listOf(false, true)) {
            doAnswer {
                val pending = directory.walkTopDown().single { it.isFile }
                assertTrue(pending.name.endsWith(".pending"))
                if (xlsx) ZipFile(pending).use { assertNotNull(it.getEntry("xl/worksheets/sheet1.xml")) }
                else assertTrue(pending.readText().endsWith("2000,23.0\n"))
                throw HistoryFailure.ClockChanged()
            }.whenever(history).checkExportAccess(access)
            try { exporter().export(access, window, xlsx); fail("Changed access must not publish a URI") }
            catch (_: HistoryFailure.ClockChanged) { }
            assertTrue(directory.listFiles().orEmpty().isEmpty())
        }
    }

    @Test fun `missing sensor creates no file and concurrent exports wait then recover after cancellation`() = runBlocking {
        whenever(preparator.prepareStreamingExport(access.sensor)).thenReturn(null)
        try { exporter().export(access, window, false); fail() } catch (_: IllegalStateException) { }
        assertFalse(directory.exists())
        whenever(preparator.prepareStreamingExport(access.sensor)).thenReturn(schema("Synthetic"))
        var calls = 0
        val started = CompletableDeferred<Unit>()
        whenever(history.records(eq(access), eq(window), any())) doSuspendableAnswer { call ->
            calls++
            if (calls == 1) { started.complete(Unit); awaitCancellation() }
            call.getArgument<suspend (List<TagSensorReading>) -> Unit>(2)(rows)
        }
        val exporter = exporter()
        val first = async(Dispatchers.Unconfined) { exporter.export(access, window, false) }
        started.await()
        val second = async(Dispatchers.Unconfined) { exporter.export(access, window, false) }
        assertEquals(1, calls)
        first.cancelAndJoin()
        assertNotNull(second.await()); assertEquals(2, calls)
        assertEquals(1, directory.listFiles().orEmpty().size)
    }
}
