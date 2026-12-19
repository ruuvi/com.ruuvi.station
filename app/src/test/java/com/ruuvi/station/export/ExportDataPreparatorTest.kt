package com.ruuvi.station.export

import android.content.Context
import com.ruuvi.station.database.domain.SensorHistoryRepository
import com.ruuvi.station.database.domain.SensorSettingsRepository
import com.ruuvi.station.database.domain.TagRepository
import com.ruuvi.station.database.tables.RuuviTagEntity
import com.ruuvi.station.database.tables.TagSensorReading
import com.ruuvi.station.units.domain.UnitsConverter
import android.app.Application
import com.raizlabs.android.dbflow.config.FlowManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.util.Date

/** The tag entity is a database model, so the database holder must exist. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class ExportDataPreparatorTest {
    private val sensor = "FA:00:00:00:00:01"
    @Before fun setup() { FlowManager.init(RuntimeEnvironment.getApplication()) }
    @After fun cleanup() { FlowManager.destroy() }

    @Test fun `concurrent legacy exports keep each files timestamps intact`() {
        val context = mock<Context>()
        whenever(context.getString(any())) doAnswer { "text${it.getArgument<Int>(0)}" }
        val tags = mock<TagRepository>()
        whenever(tags.getTagById(any())).thenReturn(RuuviTagEntity(id = sensor, temperature = 20.0, dataFormat = 5))
        val history = mock<SensorHistoryRepository>()
        whenever(history.getHistory(any(), any<Int>())) doAnswer { call ->
            val day = if (call.getArgument<String>(0) == sensor) 100L else 20000L
            (0..100).map { TagSensorReading(ruuviTagId = sensor, createdAt = Date((day * 86400 + it) * 1000), temperature = 20.0) }
        }
        val preparator = ExportDataPreparator(context, tags, history, mock<SensorSettingsRepository>(), mock<UnitsConverter>())
        val ids = listOf(sensor, "FA:00:00:00:00:02")
        val expected = ids.map { id -> preparator.prepareExportData(id)!!.rows.map { it.first() } }
        val workers = java.util.concurrent.Executors.newFixedThreadPool(2)
        try {
            val results = (0 until 40).map { index -> workers.submit<List<Any?>> {
                preparator.prepareExportData(ids[index % 2])!!.rows.map { it.first() }
            } }
            results.forEachIndexed { index, result -> assertEquals(expected[index % 2], result.get()) }
        } finally { workers.shutdownNow() }
    }

    @Test fun `a reading without humidity or pressure keeps every later value under its header`() {
        val context = mock<Context>()
        whenever(context.getString(any())) doAnswer { "text${it.getArgument<Int>(0)}" }
        val tags = mock<TagRepository>()
        // The latest reading has every measurement, so the file has every column.
        whenever(tags.getTagById(sensor)).thenReturn(RuuviTagEntity(id = sensor, temperature = 20.0,
            humidity = 40.0, pressure = 100000.0, dataFormat = 5))
        val schema = ExportDataPreparator(context, tags, mock<SensorHistoryRepository>(),
            mock<SensorSettingsRepository>(), mock<UnitsConverter>()).prepareStreamingExport(sensor)!!
        val full = TagSensorReading(ruuviTagId = sensor, createdAt = Date(0), temperature = 20.0, humidity = 40.0,
            pressure = 100000.0, rssi = -70, measurementSequenceNumber = 7)
        val complete = schema.row(full)
        assertEquals(schema.columns.size, complete.size)
        for (partial in listOf(full.copy(humidity = null), full.copy(pressure = null),
            full.copy(temperature = null, humidity = null, pressure = null))) {
            val row = schema.row(partial)
            assertEquals(schema.columns.size, row.size)
            // The last two columns are signal strength and the sequence number.
            assertEquals(listOf<Any?>(-70, 7), row.takeLast(2))
            assertEquals(complete.indexOf(-70), row.indexOf(-70))
        }
        val withoutHumidity = schema.row(full.copy(humidity = null))
        // Relative, absolute and three dew point cells are blank, not removed.
        (4..8).forEach { assertNull(withoutHumidity[it]) }
    }

    @Test fun `streaming columns include format capabilities before older cloud rows arrive`() {
        val context = mock<Context>()
        whenever(context.getString(any())) doAnswer { "text${it.getArgument<Int>(0)}" }
        val tags = mock<TagRepository>()
        val preparator = ExportDataPreparator(context, tags, SensorHistoryRepository(),
            mock<SensorSettingsRepository>(), mock<UnitsConverter>())
        for (format in listOf(3, 5, 6, 0xE0, 0xE1, 0xF0)) {
            // No local rows, and the latest cloud reading lacks both probes.
            whenever(tags.getTagById(sensor)).thenReturn(RuuviTagEntity(id = sensor, temperature = 20.0, dataFormat = format))
            val schema = preparator.prepareStreamingExport(sensor)!!
            val older = TagSensorReading(ruuviTagId = sensor, createdAt = Date(1000), temperature = 20.0,
                humidity = 40.0, pressure = 100000.0, rssi = -70)
            val row = schema.row(older)
            assertEquals(schema.columns.size, row.size)
            org.junit.Assert.assertTrue(row.contains(40.0))
            org.junit.Assert.assertTrue(row.contains(100000.0))
            val missing = schema.row(older.copy(humidity = null, pressure = null))
            assertEquals(row.size, missing.size)
            // The main/legacy path keeps its existing latest-reading schema.
            assertEquals(schema.columns.size - 9, preparator.prepareExportData(sensor)!!.columns.size)
        }
    }
}
