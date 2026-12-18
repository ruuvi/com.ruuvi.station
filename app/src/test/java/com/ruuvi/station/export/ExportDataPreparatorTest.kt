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

    @Test fun `streaming columns follow every stored reading and a sensor that never had the value keeps none`() {
        val context = mock<Context>()
        whenever(context.getString(any())) doAnswer { "text${it.getArgument<Int>(0)}" }
        val tags = mock<TagRepository>()
        // The latest reading has neither value, as after a momentary invalid measurement.
        whenever(tags.getTagById(sensor)).thenReturn(RuuviTagEntity(id = sensor, temperature = 20.0, dataFormat = 5))
        val preparator = ExportDataPreparator(context, tags, SensorHistoryRepository(),
            mock<SensorSettingsRepository>(), mock<UnitsConverter>())
        fun schema() = preparator.prepareStreamingExport(sensor)!!
        // Another sensor's readings say nothing about this one.
        TagSensorReading(ruuviTagId = "FA:00:00:00:00:02", createdAt = Date(0), humidity = 40.0, pressure = 100000.0).save()
        TagSensorReading(ruuviTagId = sensor, createdAt = Date(0), temperature = 20.0).save()
        val bare = schema().columns.size
        val older = TagSensorReading(ruuviTagId = sensor, createdAt = Date(1000), temperature = 20.0, humidity = 40.0, rssi = -70)
        assertEquals(bare, schema().row(older).size)
        older.save()
        // Relative and absolute humidity and three dew points.
        assertEquals(bare + 5, schema().columns.size)
        assertEquals(40.0, schema().row(older)[4])
        TagSensorReading(ruuviTagId = sensor, createdAt = Date(2000), pressure = 100000.0).save()
        val full = schema()
        assertEquals(bare + 9, full.columns.size)
        for (reading in listOf(older, older.copy(humidity = null), older.copy(pressure = 100000.0))) {
            val row = full.row(reading)
            assertEquals(full.columns.size, row.size); assertEquals(-70, row[row.size - 2])
        }
        // The legacy export still follows the latest reading alone.
        assertEquals(bare, preparator.prepareExportData(sensor)!!.columns.size)
    }
}
